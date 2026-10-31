package xyz.hustlytasker.task.service.impl;

import xyz.hustlytasker.notification.service.AgencyNotificationChannel;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.billing.service.EntitlementsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.task.dto.request.AssignTaskRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
import xyz.hustlytasker.task.dto.request.SaveHookGraphRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskStatusRequest;
import xyz.hustlytasker.task.dto.response.TaskBatchResultResponse;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskRawFootageResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.ProductLinkSource;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskRawFootage;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRawFootageRepository;
import xyz.hustlytasker.task.repository.ProjectFolderRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.service.TaskListFilter;
import xyz.hustlytasker.task.service.TaskService;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskAdminNotifier;
import xyz.hustlytasker.task.util.TaskFieldMasker;
import xyz.hustlytasker.task.util.TaskProfitCalculator;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusOrigin;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.task.util.TaskWageFigure;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.task.util.TaskDeadlines;

import java.math.BigDecimal;
import xyz.hustlytasker.common.fx.FxRateService;
import xyz.hustlytasker.common.fx.FxRates;
import xyz.hustlytasker.task.util.TaskPricingConversion;
import xyz.hustlytasker.task.dto.request.UpdateTaskPricingRequest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static xyz.hustlytasker.tenant.entity.WorkspaceStatus.ACTIVE;

@Slf4j
@Service
@RequiredArgsConstructor
public class TaskServiceImpl implements TaskService {

    // Cùng logger nghiệp vụ với F02/F03 (`WorkspaceServiceImpl`) — mọi thay đổi vòng đời đáng kiểm toán
    // ghi về một chỗ. F04-12: B1/B2/C1/C2/E1/E2/E3 đã có (2026-08-18); D1's các nhánh "đổi status khác"
    // (vd. resume sau feedback) vẫn không audit — chỉ 2 đích terminal (Hoàn tất/Đã huỷ) mới đáng kiểm
    // toán riêng, còn lại là chuyển tiếp nội bộ giữa các trạng thái không terminal.
    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final TaskRepository taskRepository;
    private final ProjectFolderRepository projectFolderRepository;
    private final UserRepository userRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final ClientRepository clientRepository;
    private final NotificationRepository notificationRepository;
    private final EmailService emailService;
    /**
     * F12 Giai đoạn C — cổng gác preference cho MỌI thư do một thông báo sinh ra. Ba chỗ trong file này
     * gửi thư kèm thông báo, và cả ba trước F12 đều bắn vô điều kiện: bảng {@code NotificationPreference}
     * có trong baseline từ đầu nhưng không có dòng code nào đọc nó. Xem javadoc {@code NotificationEmailGate}.
     */
    private final NotificationEmailGate notificationEmailGate;
    private final RateLimitService rateLimitService;
    private final xyz.hustlytasker.tenant.service.WorkspaceAccessService workspaceAccessService;
    // AF F4 (AF-16, Q-AF-8 = (a)): port sang payroll — sửa tiền task khi kỳ lương đã đóng. Unit test @InjectMocks không khai mock này
    // nhận null; updateTask chỉ gọi nó khi workspace có kỳ VÀ tiền thật sự đổi.
    private final xyz.hustlytasker.task.rank.PayrollCycleGateQuery payrollCycleGateQuery;
    private final xyz.hustlytasker.availability.service.AvailabilityCheckerService availabilityCheckerService;
    private final xyz.hustlytasker.task.resource.TaskResourceService taskResources;
    private final xyz.hustlytasker.task.service.TaskTableFieldsService tableFields;
    private final TaskRawFootageRepository taskRawFootageRepository;
    private final TaskAdminNotifier taskAdminNotifier;
    // Bean Spring auto-config (Jackson 3, `tools.jackson.databind.ObjectMapper`) — KHÔNG PHẢI
    // com.fasterxml.jackson.databind.ObjectMapper (Jackson 2, chỉ có mặt trên classpath vì
    // jjwt-jackson kéo theo cho JWT signing). Xem PROJECT_STATE.md §1 F01-7 cho bối cảnh đầy đủ.
    private final ObjectMapper objectMapper;
    private final xyz.hustlytasker.task.util.TaskTransitionGuard taskTransitionGuard;
    // PROMPT_P_REMAINING.md MỤC 1: task không có deadline lấy "bây giờ" qua Clock, không phải
    // LocalDateTime.now() trần — cùng luật Clock mà ClockConfig áp cho toàn dự án.
    private final java.time.Clock clock;
    private final EntitlementsService entitlementsService;
    private final AgencyNotificationDefaults agencyNotificationDefaults;
    // Task Pricing: the one source of exchange rates (live, cached, with a fallback table) — no path invents a rate.
    private final FxRateService fxRateService;
    // Spec v2 §14: every move made here (menu/drag, bulk, AI, assign, restore) writes its history row in the same transaction.
    private final TaskStatusRecorder taskStatusRecorder;
    // Spec v2 §9.6/§13 (W2): the workspace's switch C3 into the overdue flag of every task response built here — the reads
    // (list, search, detail) and the single-task writes, so a move never shows a flag the next read drops.
    private final xyz.hustlytasker.task.util.TaskDeadlineFlags taskDeadlineFlags;
    // Spec v2 W4: T4 (editors' free moves locked), "the manager" (§3) and after-commit staff notices (§15) for the status
    // moves made here. Unit tests built with @InjectMocks get null for any of these they do not mock — see the tests.
    private final xyz.hustlytasker.tenant.service.AutomationSwitches automationSwitches;
    private final xyz.hustlytasker.task.util.TaskManagerResolver taskManagerResolver;
    /** Who a task can be assigned to, beyond the folder's members. Null in @InjectMocks unit tests that do not mock it ⇒ members only. */
    private final xyz.hustlytasker.tenant.service.FolderAssigneeService folderAssigneeService;
    private final xyz.hustlytasker.task.util.TaskStaffNotifier taskStaffNotifier;
    // Spec v2 §11 (W5-A): the notices + events of moments that also happen in the review module (completion, fix confirmed,
    // feedback closed, sent to the client) — one wording and one event for every path.
    private final xyz.hustlytasker.task.util.TaskStatusNotices taskStatusNotices;
    // Confirm fix done on a document task resolves its open notes (V3, as the review page does for a cut).
    private final xyz.hustlytasker.task.repository.TaskDocumentCommentRepository taskDocumentCommentRepository;
    // §9.4/R5 (W4): an admin's manual move into A6/A7 needs a client link that works right now — the review module answers.
    private final xyz.hustlytasker.task.util.ClientLinkLookup clientLinkLookup;
    // §9.4 (W3-A): an admin's manual move into A5 is a send — the review module runs its send chain.
    private final xyz.hustlytasker.task.util.ClientSender clientSender;
    // QA S3B-003: does the task hold anything to review? Asked before its editor hands it in — the review module answers.
    private final xyz.hustlytasker.task.util.TaskSubmissionLookup taskSubmissionLookup;
    // Payroll period round A (KE-HOACH-KY-LUONG §4.4): a new task's period, a period move, the LOCKED-period guard on status
    // moves and the list's period names — asked of payroll through the task.rank port. Unit tests built with @InjectMocks that
    // create tasks mock it; the guard is only reached for a task that has a period (TaskPayrollPeriods.guarded).
    private final xyz.hustlytasker.task.util.TaskPayrollPeriods taskPayrollPeriods;
    // Video review R2 (SPEC.md §3.2): money in every task payload follows the caller's VIEW_MONEY (task::scope).
    private final xyz.hustlytasker.task.scope.ViewScopeResolver viewScopeResolver;
    // UX core-flow D13: the removed-member marker on every task response built here — the reads (list, search, cancelled,
    // detail) and the single-task writes, like the overdue flag. Unit tests built with @InjectMocks get null: no marker.
    private final xyz.hustlytasker.task.util.TaskPeople taskPeople;
    // "Duplicate task": what a copy carries and its side tables. Only duplicateTask reaches it (null in @InjectMocks tests).
    private final TaskDuplicator taskDuplicator;
    // Start gate (V107, CONTRACT 2026-10-28): the assigned editor of a not-started task gets it without content while the
    // workspace requires Start — every read and single-task response built here. Null in @InjectMocks unit tests: no gate.
    private final xyz.hustlytasker.task.util.StartGate startGate;

    @Override
    @Transactional
    public TaskResponse createTask(String callerUserId, String workspaceId, CreateTaskRequest request) {
        Task task = create(callerUserId, workspaceId, request, null);
        return taskDeadlineFlags.apply(masked(callerUserId, task, true));
    }

    /**
     * "Duplicate task" — a new task in the source's folder, made by {@link #create} (every check, the fresh status, the audit
     * and the assignment notice of a plain create) from what {@link TaskDuplicator} says the copy carries. The source is read
     * as GET /tasks/{id} reads it (a task of another folder, or none, is 404 — also when the path names another workspace);
     * the creating is checked as POST /tasks checks it (OWNER/ADMIN, ACTIVE, plan write lock); a copy that carries a price or
     * a pay also needs the caller's Money over the project (1615, nothing written). The source is never written.
     */
    @Override
    @Transactional
    public TaskResponse duplicateTask(String callerUserId, String workspaceId, String taskId,
                                      xyz.hustlytasker.task.dto.request.DuplicateTaskRequest request) {
        Task source = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER).task();
        if (!source.getWorkspaceId().equals(workspaceId)) {
            throw new AppException(ErrorCode.TASK_NOT_FOUND);
        }
        // The create's own access check, before anything about the copy is looked up (create() asks it again).
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        TaskDuplicator.Copy copy = taskDuplicator.prepare(source, request);
        Task task = create(callerUserId, workspaceId, copy.request(), copy);
        Task fresh = taskRepository.findById(task.getId()).orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        return taskDeadlineFlags.apply(masked(callerUserId, fresh, true));
    }

    /**
     * The one create of a single task — POST /tasks ({@code copy} null) and "Duplicate task" ({@code copy} = what the copy
     * carries: stamped on the row before the INSERT, its side tables written after it, instead of the request's own links).
     */
    private Task create(String callerUserId, String workspaceId, CreateTaskRequest request, TaskDuplicator.Copy copy) {
        // Rate limit check
        if (!rateLimitService.isTaskCreateAllowed(callerUserId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        // Verify caller is ADMIN+ in workspace
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);

        Workspace workspace = loadActiveWorkspace(workspaceId);
        // F17 E: khoá ghi theo gói (GRACE/LOCKED) — rule×path hàng "tạo task".
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        // Duplicate: a copied price or pay is a money write — the same gate as editing one (QA S5, 1615), before any write.
        if (copy != null && copy.carriesMoney()) {
            requireMoneyScope(callerUserId, copy.source());
        }

        // Validate client if present
        if (request.getClientId() != null) {
            clientRepository.findByIdAndProfileId(request.getClientId(), workspace.getProfileId())
                    .orElseThrow(() -> new AppException(ErrorCode.TASK_CLIENT_INVALID));
        }

        // QA VQ-16: the one mapping shared with every batch row — and the picked Manager is checked like the editor below.
        TaskCreateMapper.Fields fields = TaskCreateMapper.Fields.of(request, callerZone(callerUserId));
        // Bulk-create currency: one way of pricing per request (the currency fields or the dollar/dong ones) — else 400 — and a
        // currency nobody bills in is 1511, both before anything else is looked up or held. The amounts were already checked
        // by the request's annotations (400) over HTTP; a Java caller gets the same rule here.
        String pricingRefusal = TaskCreateMapper.pricingRefusal(fields);
        if (pricingRefusal != null) {
            throw ErrorCode.TASK_CURRENCY_UNSUPPORTED.getMessage().equals(pricingRefusal)
                    ? new AppException(ErrorCode.TASK_CURRENCY_UNSUPPORTED)
                    : new AppException(ErrorCode.BAD_REQUEST, pricingRefusal);
        }
        requirePickableManager(fields.pickedManagerId(), workspaceId);
        // Video review R1 (V08): created in a subfolder = filed in this transaction (1363 unknown / other workspace, 1366 other
        // project) — the old follow-up "move to folder" call could fail and leave the task at the project's top level.
        ErrorCode folderRefusal = projectFolderRefusal(fields.pickedProjectFolderId(), request.getClientId(), workspaceId);
        if (folderRefusal != null) {
            throw new AppException(folderRefusal);
        }
        // Payroll period round A (§4.4): a named period must be an OPEN one of this workspace (1603/1604) — held (shared) first,
        // so a Lock cannot stamp it between this check and the INSERT (the default period is held the same way, defaultFor).
        if (fields.pickedPeriodId() != null) {
            taskPayrollPeriods.holdForMove(null, fields.pickedPeriodId());
            taskPayrollPeriods.requireOpen(fields.pickedPeriodId(), workspaceId);
        }

        if (request.getAssigneeId() != null) {
            if (!isAssignable(request.getAssigneeId(), workspaceId, workspace.getProfileId())) {
                throw new AppException(ErrorCode.TASK_ASSIGNEE_NOT_IN_WORKSPACE);
            }

            LocalDateTime taskDate = availabilityTime(fields.deadline());
            if (!availabilityCheckerService.isAvailable(workspaceId, request.getAssigneeId(), taskDate)) {
                // Xem giải thích ở nhánh cùng loại trong `assignTask` — `IllegalArgumentException`
                // ở đây từng biến một lời từ chối nghiệp vụ thành 500.
                throw new AppException(ErrorCode.TASK_ASSIGNEE_UNAVAILABLE);
            }
            addAssigneeToFolder(callerUserId, request.getAssigneeId(), workspace);
        }

        String creatorAsManager = fields.pickedManagerId() == null ? creatorAsManager(callerUserId, workspaceId) : null;
        Task task = TaskCreateMapper.toTask(fields, callerUserId, creatorAsManager, workspaceId,
                workspace.getProfileId(), this::currentUsdRate, this::currentRates,
                () -> taskPayrollPeriods.defaultFor(workspaceId), LocalDateTime.now()).build();
        xyz.hustlytasker.task.util.TaskProperties.initialise(task, fields.propertySet(), taskRepository.propertyCatalog(workspace.getProfileId(), fields.clientId()));
        if (copy != null) {
            copy.applyTo(task);
        }
        task = taskRepository.save(task);
        taskRepository.flush();
        if (copy == null) {
            taskResources.legacy(callerUserId, task, xyz.hustlytasker.task.resource.TaskResourceService.legacyValues(task.getResources(),task.getReferences(),task.getCollectFilesLink(),task.getSubmissionFolder()));
        } else {
            // The source's own items (every link, in order, plus file references) — not re-derived from the packed columns.
            taskDuplicator.copyInto(callerUserId, copy, task);
        }
        taskResources.addCreated(callerUserId, task, fields.resourceItems());

        // F04-12 (audit half): B1 tạo task chưa từng có dòng audit nào, khác F02/F03 log mọi thay đổi
        // vòng đời. Đặt NGOÀI khối fire-and-forget bên dưới — cùng lý do E1 (§7.6 HISTORY_CODE_REVIEWS):
        // 1 lần notification/email lỗi không được xoá luôn dấu vết kiểm toán việc tạo task.
        AUDIT_LOG.info("event=TASK_CREATE userId={} taskId={} workspaceId={} assigneeId={} payrollPeriodId={}",
                callerUserId, task.getId(), workspaceId, task.getAssigneeId(), task.getPayrollPeriodId());
        if (copy != null) {
            AUDIT_LOG.info("event=TASK_DUPLICATE userId={} taskId={} workspaceId={} duplicatedFrom={}",
                    callerUserId, task.getId(), workspaceId, copy.source().getId());
        }

        // Notify and email (fire-and-forget, try-catch)
        if (task.getAssigneeId() != null) {
            sendAssignmentNotificationAndEmail(task, workspace);
        }

        return task;
    }

    @Override
    @Transactional
    public TaskResponse setProjectFolder(String callerUserId, String taskId, String folderId, Integer version) {
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
        Workspace workspace = loadActiveWorkspace(task);
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        if (folderId != null) {
            ProjectFolder folder = projectFolderRepository.findByIdAndWorkspaceId(folderId, task.getWorkspaceId())
                    .orElseThrow(() -> new AppException(ErrorCode.PROJECT_FOLDER_NOT_FOUND));
            if (!folder.getClientId().equals(task.getClientId())) {
                throw new AppException(ErrorCode.PROJECT_FOLDER_CLIENT_MISMATCH);
            }
        }
        if (taskRepository.casSetProjectFolder(taskId, folderId, version) == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        Task updated = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        return taskDeadlineFlags.apply(masked(callerUserId, updated, true));
    }

    @Override
    @Transactional
    public TaskResponse setPayrollPeriod(String callerUserId, String taskId, String periodId, Integer version) {
        // Same order as setProjectFolder: OWNER/ADMIN of the task's workspace (404/403 pair of loadTaskForCaller), ACTIVE, plan.
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
        Workspace workspace = loadActiveWorkspace(task);
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        PeriodMove move = planPeriodMove(task, periodId);
        Task after = move == null ? task : movePayrollPeriod(callerUserId, task, move, version);
        if(move==null && periodId!=null && !periodId.isBlank()) taskRepository.enableProperties(taskId,new String[]{"PERIOD"});
        return taskDeadlineFlags.apply(masked(callerUserId, after, true));
    }

    /** A checked period move: the task's current period (null = none) and the OPEN target of the same workspace. */
    private record PeriodMove(String fromPeriodId, String toPeriodId) {
    }

    /**
     * Payroll period round A (§4.4) — the checks of a period move, BEFORE any write of the task row (the period locks come first,
     * see TaskPayrollPeriods). Null = nothing to do: the same period as now, or blank on a task without one. Blank on a task that
     * has a period is refused (400: a period is never cleared — the task would leave payroll unseen). Then: hold both periods
     * (shared), the target an OPEN period of the task's workspace (1603/1604), the source OPEN (1604) — a task never leaves a
     * LOCKED period, nor a CLOSED one whose snapshot holds it: its pay is in that snapshot (round D: a CLOSED period lets go of
     * a task its snapshot does not hold, so it can be paid elsewhere — TaskPayrollPeriods.requireSourceReleasable). Round E
     * (owner Q1=B): a task's client invoice plays no part — an invoiced task moves like any other, its invoice keeps its own
     * period.
     */
    private PeriodMove planPeriodMove(Task task, String requestedPeriodId) {
        String target = requestedPeriodId == null || requestedPeriodId.isBlank() ? null : requestedPeriodId.trim();
        String source = task.getPayrollPeriodId();
        if (target == null) {
            if (source != null) {
                throw new AppException(ErrorCode.BAD_REQUEST);
            }
            return null;
        }
        if (target.equals(source)) {
            return null;
        }
        taskPayrollPeriods.holdForMove(source, target);
        taskPayrollPeriods.requireOpen(target, task.getWorkspaceId());
        if (source != null) {
            // The source belongs to the task's workspace (it was stamped there); a missing or foreign one is drift — not OPEN.
            taskPayrollPeriods.requireSourceReleasable(source, task);
        }
        return new PeriodMove(source, target);
    }

    /** The version-checked write of a planned move (1128 when the task moved on), its audit line, the task as it is now. */
    private Task movePayrollPeriod(String callerUserId, Task task, PeriodMove move, Integer expectedVersion) {
        if (expectedVersion == null || taskRepository.casSetPayrollPeriod(task.getId(), move.toPeriodId(), expectedVersion) == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        taskRepository.enableProperties(task.getId(), new String[]{"PERIOD"});
        AUDIT_LOG.info("event=TASK_PAYROLL_PERIOD userId={} taskId={} workspaceId={} fromPeriodId={} toPeriodId={}",
                callerUserId, task.getId(), task.getWorkspaceId(), move.fromPeriodId(), move.toPeriodId());
        return taskRepository.findById(task.getId())
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
    }

    @Override
    @Transactional
    public TaskResponse updateTask(String callerUserId, String taskId, UpdateTaskRequest request) {
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
        Workspace workspace = loadActiveWorkspace(task);
        // F17 E: khoá ghi theo gói.
        workspaceRepository.findById(task.getWorkspaceId())
                .ifPresent(w -> entitlementsService.assertWriteAllowed(w.getProfileId()));

        // Payroll period round A (§4.4): payrollPeriodId null = keep, an id = setPayrollPeriod's move. Checked (and the periods
        // held) before any write of the task row; written after the details, on the version they produced.
        PeriodMove periodMove = request.getPayrollPeriodId() == null ? null : planPeriodMove(task, request.getPayrollPeriodId());
        if (request.getPayrollPeriodId() != null && !request.touchesDetails()) {
            // The task page's Period field: the move alone — one version step, no details write.
            Task after = periodMove == null ? task : movePayrollPeriod(callerUserId, task, periodMove, request.getVersion());
            if(periodMove==null && !request.getPayrollPeriodId().isBlank()) taskRepository.enableProperties(taskId,new String[]{"PERIOD"});
            return taskDeadlineFlags.apply(masked(callerUserId, after, true));
        }

        // "Field null = giữ nguyên" (partial update) — casUpdateDetails không có ngữ nghĩa đó ở tầng
        // SQL (SET t.x = :x luôn ghi đè), nên merge phải làm ở đây trước khi gọi CAS. Trước bản vá này
        // request thiếu 1 field sẽ NULL HOÁ field đó trong DB — đúng loại lỗi "comment nói một đằng,
        // code làm một nẻo" mà DTO của chính request này đã cảnh báo trước ("Mọi field null = giữ
        // nguyên giá trị cũ") nhưng chưa từng có code thực thi lời cảnh báo đó.
        // "null = giữ nguyên" KHÔNG có nghĩa là "chuỗi rỗng cũng giữ nguyên": title toàn khoảng trắng
        // lọt qua @Size rồi bị trim() thành "" và xoá trắng title trong DB. B1/B2 chặn bằng @NotBlank,
        // ở đây @NotBlank dùng không được (null là hợp lệ và mang nghĩa "không sửa"), nên chặn tường minh.
        if (request.getTitle() != null && request.getTitle().trim().isEmpty()) {
            throw new AppException(ErrorCode.TASK_TITLE_REQUIRED);
        }

        String title = request.getTitle() != null ? request.getTitle().trim() : task.getTitle();
        // V108: the deadline is read once (TaskDeadlines.parse - 400 on a malformed value or zone), then written as its three
        // fields; a request without one keeps the task's own three.
        TaskDeadlines.Value requestedDeadline = TaskDeadlines.parse(request.getDeadline(), request.getDeadlineDate(),
                request.getDeadlineAllDay(), request.getDeadlineTimeZone(), callerZone(callerUserId));
        TaskDeadlines.Value deadlineValue = Boolean.TRUE.equals(request.getClearDeadline())
                ? null
                : requestedDeadline != null ? requestedDeadline : TaskDeadlines.Value.of(task);
        // R3' (rule "deadline null khi Hoàn tất" × path sửa task): endpoint này không đổi status nên status hiện tại của
        // task là status hiệu lực — task đã Hoàn tất không được đặt lại deadline, kể cả qua đường sửa thông tin. Revision
        // thì nay GIỮ và SỬA được hạn như mọi trạng thái khác (spec v2 Q5). Derive chứ không reject, cùng lý do C4 ở D1:
        // luật thuộc về status, giữ ở một chỗ (TaskStatusCatalog) và mọi path áp lại.
        if (TaskStatusCatalog.requiresNullDeadline(task.getStatus())) {
            deadlineValue = null;
        }
        LocalDateTime deadline = deadlineValue == null ? null : deadlineValue.utc();
        String type = request.getType() != null ? request.getType() : task.getType();
        // QA R3 VQ-05: value (payroll) and wageVND (profit, list, agreed pay) are ONE wage — one sent sets both, both sent must
        // agree (else 1601, nothing written). Neither sent keeps the task's own pair untouched.
        BigDecimal wage = TaskWageFigure.of(request.getValue(), request.getWageVND());
        BigDecimal value = wage != null ? wage : task.getValue();
        BigDecimal jobPriceUSD = request.getJobPriceUSD() != null ? request.getJobPriceUSD() : task.getJobPriceUSD();
        BigDecimal wageVND = wage != null ? wage : task.getWageVND();
        BigDecimal exchangeRate = request.getExchangeRate() != null ? request.getExchangeRate() : task.getExchangeRate();
        BigDecimal profitVND = TaskProfitCalculator.calculate(jobPriceUSD, exchangeRate, wageVND, value);
        String references = request.getReferences() != null ? request.getReferences() : task.getReferences();
        if(request.getLinks()!=null && request.getLinks().touchesReferences()) references=request.getLinks().mergeIntoReferences(references);
        String resources = request.getResources() != null ? request.getResources() : task.getResources();
        if(request.getLinks()!=null && request.getLinks().touchesResources()) resources=request.getLinks().mergeIntoResources(resources);
        String notesVi = request.getNotesVi() != null ? request.getNotesVi() : task.getNotesVi();
        String notesEn = request.getNotesEn() != null ? request.getNotesEn() : task.getNotesEn();
        String fileLink = request.getFileLink() != null ? request.getFileLink() : task.getFileLink();
        String collectFilesLink = request.getCollectFilesLink() != null ? request.getCollectFilesLink() : task.getCollectFilesLink();
        // QA VQ-16: null keeps the Manager, blank clears it, an id sets it — checked only when it changes, so a form sent
        // back with the current Manager still saves after that person's role changed.
        String managerId = task.getManagerId();
        if (request.getManagerId() != null) {
            String requested = request.getManagerId().isBlank() ? null : request.getManagerId().trim();
            if (requested != null && !requested.equals(task.getManagerId())) {
                requirePickableManager(requested, task.getWorkspaceId());
            }
            managerId = requested;
        }

        // AF F4 (AF-16, Q-AF-8 = (a)): sau khi merge, trước CAS — so trên giá trị ĐÍCH nên FE gửi lại cả form với đúng số tiền cũ vẫn qua.
        requireMoneyEditable(callerUserId, workspace, task, value, jobPriceUSD, wageVND, exchangeRate);

        int updatedRows = taskRepository.casUpdateDetails(
                taskId, title, deadline, type, value, jobPriceUSD, wageVND, exchangeRate, profitVND,
                references, resources, notesVi, notesEn, fileLink, collectFilesLink, managerId,
                request.getVersion()
        );
        if (updatedRows == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        // V108: how the deadline reads (all day, zone) - same transaction, right after the version-checked write above.
        if (deadlineValue != null) {
            taskRepository.setDeadlineReading(taskId, deadlineValue.allDay(), deadlineValue.timeZone());
        }

        var legacyChanges=xyz.hustlytasker.task.resource.TaskResourceService.legacyValues(request.getResources(),request.getReferences(),request.getCollectFilesLink(),null);
        var linkPatch=request.getLinks();
        if(linkPatch!=null) {
            if(linkPatch.getLinkRaw()!=null)legacyChanges.put("RAW_FOOTAGE",linkPatch.getLinkRaw());
            if(linkPatch.getLinkBroll()!=null)legacyChanges.put("BROLLS",linkPatch.getLinkBroll());
            if(linkPatch.getSubmissionFolder()!=null)legacyChanges.put("SUBMISSION_FOLDER",linkPatch.getSubmissionFolder());
            if(linkPatch.getReferenceLink()!=null)legacyChanges.put("REFERENCES",linkPatch.getReferenceLink());
            if(linkPatch.getScriptLink()!=null)legacyChanges.put("SCRIPT",linkPatch.getScriptLink());
        }
        taskResources.legacy(callerUserId,task,legacyChanges);
        taskRepository.enableProperties(taskId, xyz.hustlytasker.task.util.TaskProperties.touched(request));
        Task updated = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        if (periodMove != null) {
            // Same transaction, on the version the details write just produced (a lost race already failed above).
            updated = movePayrollPeriod(callerUserId, updated, periodMove, updated.getVersion());
        }
        // Caller đã được xác nhận ADMIN ở loadTaskForCaller. Video review R2: money still follows their VIEW_MONEY.
        return taskDeadlineFlags.apply(masked(callerUserId, updated, true));
    }

    @Override
    @Transactional
    public TaskResponse updatePricing(String callerUserId, String taskId, UpdateTaskPricingRequest request) {
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
        Workspace workspace = loadActiveWorkspace(task);
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        // Omitted fields keep the task's stored agreement; the conversion (an unchanged quote keeps the rate it was converted
        // at, an unchanged pay its dong figure) is TaskPricingConversion's — the same one a create with currencies uses.
        TaskPricingConversion.Agreement agreement = TaskPricingConversion.agreement(
                request.getClientCurrency(), request.getClientPrice(), request.getEditorCurrency(), request.getEditorAmount(),
                task.getClientCurrency(),
                task.getClientPrice() != null ? task.getClientPrice() : task.getJobPriceUSD(),
                task.getEditorCurrency(),
                task.getEditorAmount() != null ? task.getEditorAmount()
                        : (task.getWageVND() != null ? task.getWageVND() : task.getValue()));
        TaskPricingConversion.Stored stored = TaskPricingConversion.convert(agreement, task, fxRateService::current);
        String currency = stored.clientCurrency().name();
        String editorCurrency = stored.editorCurrency().name();

        requireMoneyEditable(callerUserId, workspace, task, stored.editorVND(), stored.jobPriceUSD(), stored.editorVND(),
                stored.exchangeRate());

        int updatedRows = taskRepository.casUpdatePricing(taskId, currency, stored.clientPrice(),
                editorCurrency, stored.editorAmount(), stored.jobPriceUSD(), stored.exchangeRate(), stored.editorVND(),
                stored.profitVND(), request.getVersion());
        if (updatedRows == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        AUDIT_LOG.info("event=TASK_PRICING userId={} taskId={} workspaceId={} clientCurrency={} editorCurrency={}",
                callerUserId, taskId, task.getWorkspaceId(), currency, editorCurrency);

        taskRepository.enableProperties(taskId, new String[]{"PRICING"});
        Task updated = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        return taskDeadlineFlags.apply(masked(callerUserId, updated, true));
    }

    /** VND per US dollar right now; the calculator's fallback if the rate service has nothing (a bare test mock). */
    private BigDecimal currentUsdRate() {
        BigDecimal rate = fxRateService.usdToVnd();
        return rate != null ? rate : TaskProfitCalculator.DEFAULT_EXCHANGE_RATE;
    }

    /** The current rate table (a create that names currencies); the fallback table if the rate service has nothing (a bare test mock). */
    private FxRates currentRates() {
        FxRates rates = fxRateService.current();
        return rates != null ? rates : TaskPricingConversion.FALLBACK_RATES;
    }

    /**
     * AF F4 (AF-16, Q-AF-8 = (a)) — sửa tiền task khi kỳ lương của workspace đã đóng. Payroll tính lương/thưởng SỐNG từ {@code Task.value}
     * ({@code TaskRepository.sumValueByAssigneeIdForStatuses}), nên sửa sau khi chốt thưởng/trả lương làm bảng lương lệch số đã trả. Bulk
     * update đi qua chính method này, nên lô và lẻ cùng một luật (hệ cũ từng lệch đúng chỗ này).
     *
     * <p>Chỉ hỏi khi một trong bốn cột tiền THẬT SỰ đổi (so {@code compareTo}, không {@code equals}: 100 và 100.00 là cùng số tiền) và
     * task có kỳ lương ({@code payrollPeriodId}, payroll period round A — thay cho {@code Workspace.cycleMonth/cycleYear}) — không kỳ
     * thì không có gì để đóng. Kỳ LOCKED/CLOSED ⇒ 1197; assignee đã PAID trong kỳ ⇒ 1348.
     *
     * <p>QA S5 (BUG-S5-008): mọi lần đổi tiền còn phải đi qua {@code VIEW_MONEY} của người gọi — xem {@link #requireMoneyScope}.
     * Trước bản vá này hai đường ghi tiền (sửa task và {@code updatePricing}) chỉ hỏi ADMIN, nên một Supervisor có Money = Off
     * vẫn sửa được thù lao editor và giá khách; chỉ giao diện che nút, server thì nhận.
     */
    private void requireMoneyEditable(String callerUserId, Workspace workspace, Task task, BigDecimal value, BigDecimal jobPriceUSD,
                                      BigDecimal wageVND, BigDecimal exchangeRate) {
        boolean moneyChanges = moneyDiffers(task.getValue(), value) || moneyDiffers(task.getJobPriceUSD(), jobPriceUSD)
                || moneyDiffers(task.getWageVND(), wageVND) || moneyDiffers(task.getExchangeRate(), exchangeRate);
        if (!moneyChanges) {
            return;
        }
        requireMoneyScope(callerUserId, task);
        if (task.getPayrollPeriodId() == null) {
            return;
        }
        // Payroll period round A: the period held (shared) before its state is read, like a status move — a Lock either
        // snapshots this task after the edit committed, or makes the edit wait and then refuses it (1197).
        taskPayrollPeriods.holdForMove(null, task.getPayrollPeriodId());
        payrollCycleGateQuery.moneyEditClosure(task.getPayrollPeriodId(), task.getAssigneeId())
                .ifPresent(closure -> {
                    throw new AppException(closure == xyz.hustlytasker.task.rank.PayrollCycleGateQuery.Closure.CYCLE_LOCKED
                            ? ErrorCode.PAYROLL_CYCLE_LOCKED
                            : ErrorCode.TASK_ASSIGNEE_ALREADY_PAID);
                });
    }

    /**
     * QA S5 (BUG-S5-008) — ai được SỬA tiền của một task: cùng phạm vi với ai được XEM nó ({@code VIEW_MONEY}, SPEC.md §2.1.3).
     * {@link xyz.hustlytasker.task.scope.MoneyVisibility#clientMoney} vì cả hai cột (giá khách và thù lao editor) là tiền của
     * project đó; "task của chính mình" (nhánh {@code wage}) cho XEM thù lao của mình chứ không cho đổi nó, nên không dùng ở đây.
     * Money = Off ⇒ 1615, cùng mã với mọi đường tiền khác (finance, export) — không phân biệt "không có quyền" với "không có dữ liệu".
     *
     * <p>Unit test dựng bằng {@code @InjectMocks} để {@code viewScopeResolver} null: bỏ qua, như {@link #moneyFor}.
     */
    private void requireMoneyScope(String callerUserId, Task task) {
        if (viewScopeResolver == null) {
            return;
        }
        if (!viewScopeResolver.money(callerUserId, task.getWorkspaceId()).clientMoney(task.getClientId())) {
            throw new AppException(ErrorCode.VIEW_NOT_PERMITTED);
        }
    }

    private static boolean moneyDiffers(BigDecimal current, BigDecimal next) {
        if (current == null || next == null) {
            return current != next;
        }
        return current.compareTo(next) != 0;
    }

    @Override
    @Transactional
    public TaskBatchResultResponse createTaskBatch(String callerUserId, String workspaceId, CreateTaskBatchRequest request) {
        int count = request.getRows().size();
        // Rate limit check
        if (!rateLimitService.isTaskCreateAllowed(callerUserId, count)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        // Verify caller is ADMIN+ in workspace (Security fix: verify first)
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);

        Workspace workspace = loadActiveWorkspace(workspaceId);
        // F17 E: batch = Velox (F04 B2) — tính năng có tên trong bảng giá; và khoá ghi theo gói.
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        entitlementsService.requireFeature(workspace.getProfileId(), "VELOX");

        List<String> taskIds = new ArrayList<>();
        List<TaskBatchResultResponse.SkippedRow> skipped = new ArrayList<>();
        // V108: the zone of a row deadline sent with an offset or as a date but no deadlineTimeZone - the caller's own.
        java.time.ZoneId callerZone = callerZone(callerUserId);

        // QA VQ-16: every row is checked BEFORE the first one is written. A refused batch (skipInvalid false) used to have
        // saved — and told the editors about — the rows before the bad one, then rolled them back: all-or-nothing in the
        // database but not in what had already gone out. Now nothing is written and nobody is told.
        List<TaskCreateMapper.Fields> accepted = new ArrayList<>();
        // Payroll period round A: one verdict per named period for the whole batch (the wizard names the same one on every row).
        Map<String, java.util.Optional<String>> periodVerdicts = new java.util.HashMap<>();
        for (int i = 0; i < request.getRows().size(); i++) {
            CreateTaskBatchRequest.Row row = request.getRows().get(i);
            String reason = validateRow(row, workspaceId, workspace.getProfileId(), periodVerdicts, callerZone);
            if (reason == null) {
                try {
                    Task probe=TaskCreateMapper.toTask(TaskCreateMapper.Fields.of(row, callerZone),callerUserId,null,workspaceId,
                        workspace.getProfileId(),()->TaskProfitCalculator.DEFAULT_EXCHANGE_RATE,
                        ()->TaskPricingConversion.FALLBACK_RATES,()->null,LocalDateTime.now(clock)).build();
                    xyz.hustlytasker.task.util.TaskProperties.initialise(probe,row.getPropertySet(),taskRepository.propertyCatalog(workspace.getProfileId(),row.getClientId()));
                    taskResources.validateCreated(callerUserId,probe,row.getResourceItems(),
                        xyz.hustlytasker.task.resource.TaskResourceService.legacyValues(probe.getResources(),probe.getReferences(),probe.getCollectFilesLink(),probe.getSubmissionFolder()));
                } catch (AppException e) {
                    reason=e.getErrorCode().getMessage();
                }
            }
            if (reason != null) {
                if (Boolean.TRUE.equals(request.getSkipInvalid())) { // OC D7: null (trường vắng) = false
                    skipped.add(TaskBatchResultResponse.SkippedRow.builder()
                            .rowIndex(i)
                            .reason(reason)
                            .build());
                    continue;
                }
                // The wizard sends one Manager for every row: a wrong one is named, not "a row is invalid".
                throw new AppException(ErrorCode.TASK_MANAGER_INVALID.getMessage().equals(reason)
                        ? ErrorCode.TASK_MANAGER_INVALID
                        // QA R3 VQ-05: a row whose value and wageVND disagree is named too, not "a row is invalid".
                        : ErrorCode.TASK_WAGE_MISMATCH.getMessage().equals(reason)
                        ? ErrorCode.TASK_WAGE_MISMATCH
                        // Bulk-create currency: the dialog's one currency for every row — named, not "a row is invalid".
                        : ErrorCode.TASK_CURRENCY_UNSUPPORTED.getMessage().equals(reason)
                        ? ErrorCode.TASK_CURRENCY_UNSUPPORTED
                        // Payroll period round A: the wizard's one period for every row — named, like the Manager.
                        : ErrorCode.PAYROLL_PERIOD_NOT_FOUND.getMessage().equals(reason)
                        ? ErrorCode.PAYROLL_PERIOD_NOT_FOUND
                        : ErrorCode.PAYROLL_PERIOD_NOT_OPEN.getMessage().equals(reason)
                        ? ErrorCode.PAYROLL_PERIOD_NOT_OPEN
                        // Video review R1 (V08): the scope's one subfolder for every row — named too.
                        : ErrorCode.PROJECT_FOLDER_NOT_FOUND.getMessage().equals(reason)
                        ? ErrorCode.PROJECT_FOLDER_NOT_FOUND
                        : ErrorCode.PROJECT_FOLDER_CLIENT_MISMATCH.getMessage().equals(reason)
                        ? ErrorCode.PROJECT_FOLDER_CLIENT_MISMATCH
                        : ErrorCode.TASK_BATCH_ROW_INVALID);
            }
            accepted.add(TaskCreateMapper.Fields.of(row, callerZone));
        }

        // Agency invites (V109): every row passed, so the outsiders among the assignees join now, before the first task is written.
        accepted.stream().map(TaskCreateMapper.Fields::assigneeId).filter(java.util.Objects::nonNull).distinct()
                .forEach(assigneeId -> addAssigneeToFolder(callerUserId, assigneeId, workspace));

        // [ADD-11] a: a row without a picked Manager gets the creator — asked once for the whole batch.
        String creatorAsManager = accepted.stream().anyMatch(f -> f.pickedManagerId() == null)
                ? creatorAsManager(callerUserId, workspaceId)
                : null;
        // Payroll period round A (§4.4): rows naming no period (a folder scan's always) get the workspace's newest OPEN
        // period — asked once for the batch, and only if a row needs it.
        String[] defaultPeriod = new String[1];
        boolean[] defaultAsked = new boolean[1];
        java.util.function.Supplier<String> batchDefaultPeriod = () -> {
            if (!defaultAsked[0]) {
                defaultPeriod[0] = taskPayrollPeriods.defaultFor(workspaceId);
                defaultAsked[0] = true;
            }
            return defaultPeriod[0];
        };
        // Bulk-create currency: rows that name currencies are converted at ONE rate table for the whole batch — read once, and
        // only if a row needs it.
        FxRates[] batchRates = new FxRates[1];
        java.util.function.Supplier<FxRates> batchCurrentRates = () -> {
            if (batchRates[0] == null) {
                batchRates[0] = currentRates();
            }
            return batchRates[0];
        };
        List<Task> createdTasks = new ArrayList<>();
        for (TaskCreateMapper.Fields fields : accepted) {
            // The same mapping as createTask (TaskCreateMapper) — the two paths can no longer keep different fields.
            Task task = TaskCreateMapper.toTask(fields, callerUserId, creatorAsManager, workspaceId,
                    workspace.getProfileId(), this::currentUsdRate, batchCurrentRates, batchDefaultPeriod,
                    LocalDateTime.now()).build();
            xyz.hustlytasker.task.util.TaskProperties.initialise(task, fields.propertySet(), taskRepository.propertyCatalog(workspace.getProfileId(), fields.clientId()));
            task = taskRepository.save(task);
            taskRepository.flush();
            taskResources.legacy(callerUserId, task, xyz.hustlytasker.task.resource.TaskResourceService.legacyValues(task.getResources(),task.getReferences(),task.getCollectFilesLink(),task.getSubmissionFolder()));
            taskResources.addCreated(callerUserId, task, fields.resourceItems());
            taskIds.add(task.getId());
            createdTasks.add(task);
        }
        // Resource validation/persistence for every row must succeed before any external notification.
        for (Task task : createdTasks) {
            if (task.getAssigneeId() != null) {
                sendAssignmentNotificationAndEmail(task, workspace);
            }
        }

        // F04-12 (audit half): một dòng tổng kết cho cả batch, đúng khuôn WORKSPACE_ROLLOVER (một dòng
        // audit cho cả lượt, không phải một dòng mỗi Task) — batch có thể tạo hàng chục row cùng lúc.
        AUDIT_LOG.info("event=TASK_BATCH_CREATE userId={} workspaceId={} count={} skipped={}",
                callerUserId, workspaceId, taskIds.size(), skipped.size());

        return TaskBatchResultResponse.builder()
                .count(taskIds.size())
                .taskIds(taskIds)
                .skipped(skipped)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TaskListItemResponse> getTasks(String callerUserId, String workspaceId, String status, String assigneeId,
                                               Integer clientId, TaskListFilter filter, Pageable pageable) {
        // Một query duy nhất vừa làm guard MEMBER+ vừa cho biết caller có phải admin không (để mask
        // field theo B5) — trước đây verifyAccess rồi query lại chính row WorkspaceMember đó lần nữa.
        WorkspaceMember member = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (!member.getRole().isAtLeast(WorkspaceRole.MEMBER)) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
        assertStaffAccess(workspaceId);
        boolean isAdmin = isAdmin(member.getRole());
        // Editor scope: a MEMBER's list is only ever their own tasks, whatever assignee filter was sent — the
        // marketplace has its own endpoint for the unassigned pool.
        if (!isAdmin) {
            assigneeId = callerUserId;
            if (filter != null) {
                // The period filter stays: an editor may look at their own tasks of one period (the period is not money).
                // So does the subfolder (V08): it narrows their own tasks, it never widens them.
                filter = new TaskListFilter(java.util.Set.of(), false, filter.kinds(), filter.periodId(), filter.withoutPeriod(),
                        filter.projectFolderId());
            }
        }

        Page<Task> tasks;
        if (filter != null && !filter.isEmpty()) {
            tasks = findFiltered(workspaceId, status, assigneeId, clientId, filter, pageable);
        } else if (clientId == null) {
            tasks = taskRepository.findByWorkspaceIdWithFilters(workspaceId, status, assigneeId, pageable);
        } else {
            List<Integer> clientIds = clientScope(workspaceId, clientId);
            tasks = clientIds.isEmpty()
                    ? Page.empty(pageable)
                    : taskRepository.findByWorkspaceIdWithFiltersAndClientIds(workspaceId, status, assigneeId, clientIds, pageable);
        }
        return listRows(callerUserId, workspaceId, member.getRole(), tasks);
    }

    /**
     * One folder's rows, as a list shows them to the caller. Everything per row is read once for the whole page: a list holds
     * hundreds of rows, and Global View many such pages.
     */
    private Page<TaskListItemResponse> listRows(String callerUserId, String workspaceId, WorkspaceRole role, Page<Task> tasks) {
        // Video review R2 (SPEC.md §3.2): who sees which tasks is unchanged here; their money follows VIEW_MONEY.
        xyz.hustlytasker.task.scope.MoneyVisibility money = moneyFor(callerUserId, workspaceId);
        // Start gate: which rows are the caller's own not-started tasks while the workspace requires Start.
        xyz.hustlytasker.task.util.StartGate.Viewer gate = gateFor(callerUserId, workspaceId, role);
        List<TaskListItemResponse> open = new ArrayList<>();
        Page<TaskListItemResponse> rows = tasks.map(task -> {
            // A locked row is a whitelist built from the entity: no resource items or tags are looked up for it.
            if (gate != null && gate.locked(task)) {
                return xyz.hustlytasker.task.util.StartGate.lockedListItem(task);
            }
            TaskListItemResponse row = TaskFieldMasker.mask(TaskListItemResponse.fromEntity(task), money);
            open.add(row);
            return row;
        });
        taskResources.fillAll(callerUserId, workspaceId, open);
        if (tableFields != null) {
            Map<String, List<xyz.hustlytasker.task.dto.response.TagCategoryResponse>> tags =
                    tableFields.tagsByTask(workspaceId, open.stream().map(TaskListItemResponse::getId).toList());
            open.forEach(row -> row.setTags(tags.getOrDefault(row.getId(), List.of())));
        }
        return withRemovedMarkers(taskPayrollPeriods.withNames(workspaceId, taskDeadlineFlags.apply(workspaceId, rows)));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TaskListItemResponse> getProfileTasks(String callerUserId, String profileId, Map<String, WorkspaceRole> roleByFolder,
                                                      xyz.hustlytasker.task.service.ProfileTaskQuery query, Pageable pageable) {
        List<String> managed = roleByFolder.entrySet().stream().filter(e -> isAdmin(e.getValue())).map(Map.Entry::getKey).toList();
        List<String> own = roleByFolder.entrySet().stream().filter(e -> !isAdmin(e.getValue())).map(Map.Entry::getKey).toList();
        List<Integer> clientIds = query.clientId() == null ? List.of(-1) : clientsOf(profileId, query.clientId());
        if (roleByFolder.isEmpty() || clientIds.isEmpty()) {
            return Page.empty(pageable);
        }
        TaskListFilter filter = query.filter();
        java.util.Set<String> assignees = new java.util.HashSet<>(filter.assigneeIds());
        if (query.assigneeId() != null) {
            assignees.add(query.assigneeId());
        }
        Page<Task> tasks = taskRepository.findForGlobalList(
                managed.isEmpty() ? List.of("") : managed, own.isEmpty() ? List.of("") : own, callerUserId, query.status(),
                query.finished() == null, Boolean.TRUE.equals(query.finished()), TaskStatusCatalog.COMPLETED,
                query.clientId() == null, clientIds,
                assignees.isEmpty() && !filter.unassigned(), assignees.isEmpty() ? List.of("") : assignees, filter.unassigned(),
                filter.kinds().isEmpty(), filter.kinds().isEmpty() ? List.of(TaskKind.MEDIA) : filter.kinds(),
                filter.anyPeriod(), filter.withoutPeriod(), filter.periodId() == null ? "" : filter.periodId(),
                filter.anyProjectFolder(), filter.projectFolderId() == null ? "" : filter.projectFolderId(),
                query.text().isEmpty(), "%" + escapeLike(query.text().toLowerCase(java.util.Locale.ROOT)) + "%",
                pageable);
        // Each row as its own folder builds it; the page keeps the query's order across folders.
        Map<String, TaskListItemResponse> rows = new java.util.HashMap<>();
        tasks.getContent().stream().collect(java.util.stream.Collectors.groupingBy(Task::getWorkspaceId)).forEach((folder, list) ->
                listRows(callerUserId, folder, roleByFolder.get(folder), new org.springframework.data.domain.PageImpl<>(list))
                        .forEach(row -> rows.put(row.getId(), row)));
        return tasks.map(task -> rows.get(task.getId()));
    }

    /**
     * VX-D27: the list with several assignees / kinds. The single legacy {@code assigneeId} joins the set. Empty
     * collections are replaced by a sentinel (never matched) and the matching any* flag, so JPQL {@code IN} stays valid.
     */
    private Page<Task> findFiltered(String workspaceId, String status, String assigneeId, Integer clientId,
                                    TaskListFilter filter, Pageable pageable) {
        List<Integer> clientIds = clientId == null ? List.of(-1) : clientScope(workspaceId, clientId);
        if (clientIds.isEmpty()) {
            return Page.empty(pageable);
        }
        java.util.Set<String> assignees = new java.util.HashSet<>(filter.assigneeIds());
        if (assigneeId != null) {
            assignees.add(assigneeId);
        }
        boolean anyAssignee = assignees.isEmpty() && !filter.unassigned();
        return taskRepository.findForTaskList(workspaceId, status,
                clientId == null, clientIds,
                anyAssignee, assignees.isEmpty() ? List.of("") : assignees, filter.unassigned(),
                filter.kinds().isEmpty(), filter.kinds().isEmpty() ? List.of(TaskKind.MEDIA) : filter.kinds(),
                // Payroll period round A: "" is the never-matching sentinel when no single period is asked for.
                filter.anyPeriod(), filter.withoutPeriod(), filter.periodId() == null ? "" : filter.periodId(),
                // Video review R1 (V08): the subfolder — "" never matches when none is asked for. A folder of another
                // workspace matches nothing (the workspace clause above), so an unknown id is an empty page, not a probe.
                filter.anyProjectFolder(), filter.projectFolderId() == null ? "" : filter.projectFolderId(),
                pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TaskListItemResponse> searchTasks(String callerUserId, String workspaceId, String text, Pageable pageable) {
        // Cùng guard của getTasks: một query WorkspaceMember vừa kiểm MEMBER+ vừa cho biết có che tiền không.
        WorkspaceMember member = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (!member.getRole().isAtLeast(WorkspaceRole.MEMBER)) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
        assertStaffAccess(workspaceId);
        boolean isAdmin = isAdmin(member.getRole());

        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            return Page.empty(pageable);
        }
        String pattern = "%" + escapeLike(trimmed.toLowerCase(java.util.Locale.ROOT)) + "%";
        // Editor scope: an editor searches their own tasks only.
        Page<Task> found = isAdmin
                ? taskRepository.searchByTitle(workspaceId, pattern, pageable)
                : taskRepository.searchByTitleForAssignee(workspaceId, callerUserId, pattern, pageable);
        return listRows(callerUserId, workspaceId, member.getRole(), found);
    }

    /** {@code \} trước, rồi {@code %} {@code _} — khớp {@code ESCAPE '\'} của {@code TaskRepository.searchByTitle}. */
    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    @Override
    @Transactional(readOnly = true)
    public TaskResponse getTask(String callerUserId, String taskId) {
        TaskAccessGuard.TaskContext ctx = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER);
        // C1-mask (audit F05 2026-08-19): endpoint này chỉ đòi MEMBER của workspace, không đòi caller
        // là assignee — nên trước bản vá này MỌI member đọc được framePassword/frameUsername của MỌI
        // task trong workspace, kể cả task người khác đang giữ. isOwner = caller đúng là assignee HIỆN
        // TẠI; task chưa ai claim (assigneeId null) cũng không lộ credential cho ai xem trước.
        // Video review R2: money by the caller's VIEW_MONEY (their own pay stays theirs); credentials as before.
        return taskDeadlineFlags.apply(masked(callerUserId, ctx.task(), ctx.isAdmin()));
    }

    // G3 (IDOR): mọi endpoint /tasks/{taskId} phải trả về CÙNG một response cho "taskId không tồn tại"
    // và "task có thật nhưng thuộc workspace khác". Trước đây hai nhánh đó tách thành TASK_NOT_FOUND
    // (404) và WORKSPACE_ACCESS_DENIED (403), tức chính cặp mã lỗi là oracle dò được taskId thật.
    // Role không đủ thì MỚI trả TASK_ACCESS_DENIED: lúc ấy caller đã chứng minh mình ở trong workspace
    // nên biết task tồn tại là thông tin nghiệp vụ hợp lệ, không phải rò rỉ (đúng chuẩn F03-6).
    // Gộp luôn lần query WorkspaceMember thứ hai mà getTask/getTasks trước đây phải chạy lại sau
    // verifyAccess chỉ để biết caller có phải admin không.
    //
    // F05 C (sửa 2026-08-21): thân method chuyển hẳn sang TaskAccessGuard.resolveContext — bản static
    // nhận repository qua tham số, nên hợp nhất được mà KHÔNG thêm dependency vào constructor lớp này
    // (8 test file dùng @InjectMocks sẽ null-hoá field mới, và tệ hơn là phải mock đi chính phần logic
    // IDOR mà chúng đang kiểm thật). Bản trước giữ 2 bản sao của cùng guard: cặp 404/403 này phải
    // giống nhau TỪNG mã lỗi ở mọi endpoint, lệch một lần là thành oracle dò taskId có thật.
    /**
     * Video review R2 (SPEC.md §2.1.3 / §3.2): a task as the caller may see it — money by their effective VIEW_MONEY (their
     * own pay always theirs), the Frame.io login by the role rule ({@code isAdmin}) or being the assignee. Every single-task
     * response of this service goes through here, the writes included: a Supervisor without Money who edits a task never
     * gets its prices back in the answer.
     */
    private TaskListItemResponse resourceListItem(String caller,TaskListItemResponse response) {
        taskResources.fill(response,caller);
        if (tableFields != null) response.setTags(tableFields.tags(caller, response.getId()));
        return response;
    }

    private TaskResponse masked(String callerUserId, Task task, boolean isAdmin) {
        // Start gate: the caller's own not-started task while the workspace requires Start — identity and status only, no
        // resource items or tags looked up at all (StartGate.lockedView is a whitelist, built from the entity).
        if (!isAdmin && startGate != null && startGate.isLocked(callerUserId, task)) {
            TaskResponse locked = xyz.hustlytasker.task.util.StartGate.lockedView(task);
            return taskPeople == null ? locked : taskPeople.mark(locked);
        }
        var response=TaskFieldMasker.mask(TaskResponse.fromEntity(task), moneyFor(callerUserId, task.getWorkspaceId()), isAdmin);
        taskResources.fill(response,callerUserId);
        // D13: whether the assignee / Manager is still on the folder — every single-task response of this service.
        return taskPeople == null ? response : taskPeople.mark(response);
    }

    /** The Start gate for one page of one workspace (the switch read at most once); null when unwired (unit tests). */
    private xyz.hustlytasker.task.util.StartGate.Viewer gateFor(String callerUserId, String workspaceId, WorkspaceRole role) {
        return startGate == null ? null : startGate.viewer(callerUserId, workspaceId, role);
    }

    /** D13: the removed-member marker on a page of rows (one member query per page); unwired in @InjectMocks unit tests. */
    private Page<TaskListItemResponse> withRemovedMarkers(Page<TaskListItemResponse> page) {
        return taskPeople == null ? page : taskPeople.markAll(page);
    }

    /** The caller's money visibility, read on every request (P08). Unit tests built with @InjectMocks leave it unwired: none. */
    private xyz.hustlytasker.task.scope.MoneyVisibility moneyFor(String callerUserId, String workspaceId) {
        return viewScopeResolver == null ? xyz.hustlytasker.task.scope.MoneyVisibility.none(callerUserId)
                : viewScopeResolver.money(callerUserId, workspaceId);
    }

    private TaskAccessGuard.TaskContext loadTaskForCaller(String callerUserId, String taskId, WorkspaceRole minRole) {
        TaskAccessGuard.TaskContext ctx = TaskAccessGuard.resolveContext(taskRepository, workspaceMemberRepository, callerUserId, taskId, minRole);
        assertStaffAccess(ctx.task().getWorkspaceId());
        return ctx;
    }

    /**
     * AF A3 (N44 (4), D-AF-4): hai đường đọc của module này đi vòng qua WorkspaceAccessService (đọc WorkspaceMember thẳng để trả
     * cùng một mã lỗi) nên phải tự hỏi khoá LOCKED. Workspace không có dòng (mock ở unit test) ⇒ bỏ qua — xem
     * WorkspaceAccessServiceImpl; mọi đường thật đều nạp Workspace ngay sau.
     */
    private void assertStaffAccess(String workspaceId) {
        if (workspaceId == null) {
            return;
        }
        workspaceRepository.findById(workspaceId).map(Workspace::getProfileId).ifPresent(entitlementsService::assertStaffAccessAllowed);
    }

    /**
     * The client plus, for a root client, its ACTIVE sub-clients — scoped to the workspace's profile, so a
     * foreign client id resolves to an empty list (empty page) exactly like a missing one.
     */
    private List<Integer> clientScope(String workspaceId, Integer clientId) {
        String profileId = workspaceRepository.findById(workspaceId).map(Workspace::getProfileId).orElse(null);
        return profileId == null ? List.of() : clientsOf(profileId, clientId);
    }

    private List<Integer> clientsOf(String profileId, Integer clientId) {
        return clientRepository.findByIdAndProfileId(clientId, profileId)
                .map(client -> {
                    List<Integer> ids = new ArrayList<>();
                    ids.add(client.getId());
                    if (client.getParentId() == null) {
                        clientRepository.findByProfileIdAndParentIdAndStatus(profileId, client.getId(), "ACTIVE")
                                .forEach(child -> ids.add(child.getId()));
                    }
                    return ids;
                })
                .orElseGet(List::of);
    }

    private static boolean isAdmin(WorkspaceRole role) {
        return TaskAccessGuard.isAdmin(role);
    }

    // Workspace phải còn ACTIVE mới cho ghi — verifyAccess/WorkspaceMember không bao giờ load Workspace
    // nên workspace trong thùng rác vẫn pass (đúng lỗ hổng F02-2/F03 B2 đã vá ở chỗ khác).
    private Workspace loadActiveWorkspace(String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        return workspace;
    }

    // OPEN_ITEMS H5 (F05-R6) — "Task.profileId tồn tại nhưng không ai canh". Every WRITE path already
    // loads the task's Workspace via loadActiveWorkspace(String), so cross-checking profileId here is
    // free (no extra query) — this overload is the one detection point H5 said didn't exist. Log-only,
    // not a thrown AppException: nobody has measured whether any row already carries a mismatch (Neon
    // import, or a future write path that derives profileId independently), and this table has no CHECK
    // constraint — same "shadow mode before enforcement" discipline D8 used for MonthlyRank.rank. Read
    // paths (getTask, getTasks) are deliberately NOT wired to this — they don't load Workspace today, and
    // adding a query to the highest-traffic endpoint just to detect a data-integrity issue isn't worth the
    // per-request cost. Task.profileId is always derived from workspace.getProfileId() at creation
    // (createTask/createTasksBatch) and never part of any update request, so this should never actually
    // fire against data this codebase itself produced — it exists to catch pre-existing drift or a future
    // regression, not a live threat model.
    private Workspace loadActiveWorkspace(Task task) {
        Workspace workspace = loadActiveWorkspace(task.getWorkspaceId());
        if (task.getProfileId() != null && workspace.getProfileId() != null
                && !task.getProfileId().equals(workspace.getProfileId())) {
            log.warn("[H5] Task {} carries profileId={} but its Workspace {} has profileId={} — drift, not guessed",
                    task.getId(), task.getProfileId(), workspace.getId(), workspace.getProfileId());
        }
        return workspace;
    }

    @Override
    @Transactional
    public TaskResponse assignTask(String callerUserId, String taskId, AssignTaskRequest request) {
        String assigneeId = request.getAssigneeId();
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();

        Workspace workspace = loadActiveWorkspace(task);
        // F17 F: khoá ghi theo gói — ô "giao task" của bảng rule × path (E để trống, F đóng).
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        requireNotCancelled(task);
        requireNotCompleted(task);
        if (!isAssignable(assigneeId, task.getWorkspaceId(), workspace.getProfileId())) {
            throw new AppException(ErrorCode.TASK_ASSIGNEE_NOT_IN_WORKSPACE);
        }

        // Round A2 (owner Q6, 2026-10-12): rank grading is gone — no rank guard (its error code was retired in round E).

        LocalDateTime taskDate = availabilityTime(TaskDeadlines.Value.of(task));
        if (!availabilityCheckerService.isAvailable(task.getWorkspaceId(), assigneeId, taskDate)) {
            // P1 Giai đoạn E. Trước đây `IllegalArgumentException` ⇒ không handler ⇒ **500**: một
            // lời từ chối nghiệp vụ bình thường ("người này đang bận") hiện ra với client như sự cố
            // máy chủ. Cùng khuôn guard ngay trên (TASK_ASSIGNEE_NOT_IN_WORKSPACE).
            throw new AppException(ErrorCode.TASK_ASSIGNEE_UNAVAILABLE);
        }
        // In this transaction: the version conflict below undoes the join with the assignment.
        addAssigneeToFolder(callerUserId, assigneeId, workspace);

        String oldAssigneeId = task.getAssigneeId();
        // A4: so với version CLIENT gửi lên, không phải version vừa đọc vài dòng trên trong cùng
        // transaction — cái sau thì điều kiện CAS gần như không bao giờ sai và lost update lọt hết.
        int updateRows = taskRepository.casAssign(
                taskId,
                assigneeId,
                TaskStatusCatalog.statusForAssignee(assigneeId), // C4 — cùng helper với B1/B2/C2/D1
                ClaimSource.ADMIN,
                LocalDateTime.now(),
                callerUserId,
                request.getVersion()
        );

        if (updateRows == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        
        taskRepository.enableProperties(taskId, new String[]{"ASSIGNEE"});
        Task updatedTask = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        // R4: giao lại có thể kéo status về "Nhận task" — đó cũng là một lần đổi status (§14).
        recordStatusChange(task, updatedTask, callerUserId, TaskStatusHistory.Trigger.ASSIGNMENT);

        // F04-12 (audit half): C1 giao task — trước ngoài fire-and-forget bên dưới, cùng lý do B1/E1.
        AUDIT_LOG.info("event=TASK_ASSIGN userId={} taskId={} workspaceId={} assigneeId={} previousAssigneeId={}",
                callerUserId, taskId, updatedTask.getWorkspaceId(), assigneeId, oldAssigneeId);

        sendAssignmentEvent(updatedTask, workspace, oldAssigneeId);
        return taskDeadlineFlags.apply(masked(callerUserId, updatedTask, true));
    }

    @Override
    @Transactional
    public TaskResponse unassignTask(String callerUserId, String taskId, Integer expectedVersion) {
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();

        Workspace workspace = loadActiveWorkspace(task);
        // F17 F: khoá ghi theo gói — ô "thu hồi task".
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        if (task.getAssigneeId() == null) {
            return taskDeadlineFlags.apply(masked(callerUserId, task, true));
        }
        Task updatedTask = returnToQueue(callerUserId, task, workspace, expectedVersion,
                TaskStatusHistory.Trigger.ASSIGNMENT);
        taskRepository.enableProperties(taskId,new String[]{"ASSIGNEE"});
        return taskDeadlineFlags.apply(masked(callerUserId, updatedTask, true));
    }

    /**
     * Spec v2 G4 — the manager returns a task to the queue ("Đang đợi giao"): ONE domain operation for the unassign button
     * (C2), the bulk unassign, and an admin's "Đang đợi giao" picked in the status menu, the bulk bar or MCP (QA VQ-32:
     * that pick used to be derived back to "Nhận task", keeping the editor). R3'/R4/§4: the editor, the assigner and the
     * deadline go in the same version-checked write ({@code casUnassign} writes all three null), with one history row.
     * The caller has checked access, the workspace and the plan.
     */
    private Task returnToQueue(String callerUserId, Task task, Workspace workspace, Integer expectedVersion,
                               TaskStatusHistory.Trigger trigger) {
        // §4 "Đã hủy: giữ người nhận để khôi phục" — thu hồi task đã huỷ là mất người đó và để lại row lưu trữ không khôi phục được.
        requireNotCancelled(task);
        requireNotCompleted(task);

        String taskId = task.getId();
        String oldAssigneeId = task.getAssigneeId();
        // R3'/R4: về hàng đợi = gỡ người nhận, "người giao" VÀ hạn chót trong cùng một câu (casUnassign ghi cứng cả ba null).
        int updateRows = taskRepository.casUnassign(
                taskId,
                TaskStatusCatalog.statusForAssignee(null), // C4 — thu hồi ⇒ "Đang đợi giao"
                ClaimSource.ADMIN,
                expectedVersion
        );

        if (updateRows == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }

        Task updatedTask = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        recordStatusChange(task, updatedTask, callerUserId, trigger);

        // F04-12 (audit half): C2 thu hồi — trước khối fire-and-forget bên dưới, cùng lý do B1/C1/E1. Tới đây chắc chắn có
        // thay đổi thật để ghi (unassignTask lọc no-op; đường đổi status chỉ vào đây khi rời một status khác hoặc gỡ người).
        AUDIT_LOG.info("event=TASK_UNASSIGN userId={} taskId={} workspaceId={} previousAssigneeId={}",
                callerUserId, taskId, updatedTask.getWorkspaceId(), oldAssigneeId);

        // Spec v2 §11 general rules (W5-A): after commit, never the actor, a failure never undoes the unassignment — the old
        // in-transaction save + try/catch could not keep that promise (rollback-only). Last step of the move (F17-1).
        notifyUnassigned(updatedTask, workspace, oldAssigneeId, callerUserId);
        return updatedTask;
    }


    /**
     * The editor taken off a task (unassigned, or reassigned to someone else) hears it — English (owner 2026-10-04), with
     * the task to open, written after commit through the one staff-notice path (§11 general rules, W5-A).
     */
    private void notifyUnassigned(Task task, Workspace workspace, String oldAssigneeId, String actorUserId) {
        if (oldAssigneeId == null || oldAssigneeId.equals(task.getAssigneeId())) {
            return;
        }
        try {
            taskStaffNotifier.send(List.of(xyz.hustlytasker.task.util.TaskStaffNotifier.Notice.builder()
                    .userId(oldAssigneeId)
                    .type(NotificationType.TASK_UNASSIGNED)
                    .title(TITLE_UNASSIGNED)
                    .body("You were taken off " + quoted(task.getTitle())
                            + (workspace == null || workspace.getName() == null ? "" : " in " + workspace.getName()) + ".")
                    .taskId(task.getId())
                    .actorId(actorUserId)
                    .build()));
        } catch (RuntimeException e) {
            log.error("Failed to queue the unassignment notice for task {}", task.getId(), e);
        }
    }

    private void sendAssignmentEvent(Task task, Workspace workspace, String oldAssigneeId) {
        // The editor taken off the task by this reassignment (W5-A: after commit, never the actor).
        notifyUnassigned(task, workspace, oldAssigneeId, task.getAssignedById());
        try {
            // Gửi thông báo & email cho Editor mới
            User assignee = userRepository.findById(task.getAssigneeId()).orElse(null);
            // VX-E18: the agency's defaults for "Task assigned" — in-app and email each.
            boolean inApp = agencyNotificationDefaults.allows(workspace.getProfileId(),
                    AgencyNotificationEvent.TASK_ASSIGNED, AgencyNotificationChannel.IN_APP);
            boolean mail = agencyNotificationDefaults.allows(workspace.getProfileId(),
                    AgencyNotificationEvent.TASK_ASSIGNED, AgencyNotificationChannel.EMAIL);
            if (assignee != null && (inApp || mail)) {
                // F12 retrofit (1/5): saveAndFlush chứ không save — cổng email chạy một câu UPDATE
                // theo id (claimForEmail) và một dòng chưa flush thì update trúng 0 dòng.
                Notification saved = notificationRepository.saveAndFlush(AgencyNotificationDefaults.quietIfInAppOff(
                        Notification.builder()
                        .userId(assignee.getId())
                        .type(NotificationType.TASK_ASSIGNED)
                        .taskId(task.getId())
                        // English (owner 2026-10-04); the email keeps its own template (sendTaskAssignedEmail).
                        .title(TITLE_ASSIGNED)
                        .body("You were assigned " + quoted(task.getTitle()) + " in " + workspace.getName() + ".")
                        .actorId(task.getAssignedById())
                        .build(), inApp));
                // F12: thư này KHÔNG đổi một chữ nào — chỉ đi thêm qua cổng gác preference. Trước F12
                // nó bắn vô điều kiện, tức "tắt email" trên trang cài đặt không có tác dụng gì ở đây.
                if (mail) {
                    notificationEmailGate.maybeSend(saved, email ->
                            emailService.sendTaskAssignedEmail(email, task.getTitle(), workspace.getName()));
                }
            }
        } catch (Exception e) {
            log.error("Failed to send task assignment notification/email for task {}", task.getId(), e);
        }
    }

    /** QA VQ-16 — a picked Manager (null = none) must be an active OWNER/ADMIN of the workspace (TaskManagerResolver). */
    private void requirePickableManager(String managerId, String workspaceId) {
        if (managerId != null && !taskManagerResolver.canBeManager(managerId, workspaceId)) {
            throw new AppException(ErrorCode.TASK_MANAGER_INVALID);
        }
    }

    /**
     * Catalogue [ADD-11] a — a task created without a picked Manager is managed by its creator, on every create path (the
     * wizard, "Several tasks", a folder scan, an accepted client request, MCP). The creator already passed
     * {@code verifyAccess(ADMIN)}; the same rule as a pick still applies (an active OWNER/ADMIN), else no Manager.
     */
    private String creatorAsManager(String callerUserId, String workspaceId) {
        return taskManagerResolver.canBeManager(callerUserId, workspaceId) ? callerUserId : null;
    }

    /**
     * V108 - the caller's own zone ({@code User.timeZone}; Vietnam when unset or unknown): the zone of a deadline they send
     * with an offset or as a date without naming {@code deadlineTimeZone}.
     */
    private java.time.ZoneId callerZone(String callerUserId) {
        if (callerUserId == null || userRepository == null) {
            return TaskDeadlines.ZONE;
        }
        return TaskDeadlines.zoneOr(userRepository.findById(callerUserId).map(User::getTimeZone).orElse(null),
                TaskDeadlines.ZONE);
    }

    /** {@link TaskDeadlines#availabilityTime} on the bean clock. */
    private LocalDateTime availabilityTime(TaskDeadlines.Value deadline) {
        return TaskDeadlines.availabilityTime(deadline, clock);
    }

    /** A member of the folder, or an active agency member, who joins it with the assignment (owner decision 2026-10-31). */
    private boolean isAssignable(String userId, String workspaceId, String profileId) {
        return workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, workspaceId).isPresent()
                || (folderAssigneeService != null && folderAssigneeService.canJoin(userId, profileId));
    }

    private void addAssigneeToFolder(String callerUserId, String assigneeId, Workspace workspace) {
        if (folderAssigneeService != null) {
            folderAssigneeService.addIfOutsider(callerUserId, assigneeId, workspace);
        }
    }

    private String validateRow(CreateTaskBatchRequest.Row row, String workspaceId, String profileId,
                               Map<String, java.util.Optional<String>> periodVerdicts, java.time.ZoneId callerZone) {
        if (row.getTitle() == null || row.getTitle().trim().isEmpty()) {
            return "Title is required";
        }
        // V108: a malformed deadline or zone skips the row (or refuses the batch, 1134) instead of failing the whole call.
        TaskDeadlines.Value rowDeadline;
        try {
            rowDeadline = TaskDeadlines.parse(row.getDeadline(), row.getDeadlineDate(), row.getDeadlineAllDay(),
                    row.getDeadlineTimeZone(), callerZone);
        } catch (AppException e) {
            return e.getMessage();
        }
        if (row.getJobPriceUSD() != null && row.getJobPriceUSD().compareTo(BigDecimal.ZERO) < 0) {
            return "jobPriceUSD không được âm";
        }
        if (row.getWageVND() != null && row.getWageVND().compareTo(BigDecimal.ZERO) < 0) {
            return "wageVND không được âm";
        }
        if (row.getValue() != null && row.getValue().compareTo(BigDecimal.ZERO) < 0) {
            return "value không được âm";
        }
        // QA R3 VQ-05 — the message doubles as the batch's 1601 marker (same pattern as 1595 below).
        if (TaskWageFigure.conflicts(row.getValue(), row.getWageVND())) {
            return ErrorCode.TASK_WAGE_MISMATCH.getMessage();
        }
        if (row.getExchangeRate() != null && row.getExchangeRate().compareTo(BigDecimal.ZERO) < 0) {
            return "exchangeRate không được âm";
        }
        // Bulk-create currency — the single request's rules (one way of pricing, amounts, currency); the 1511 message doubles
        // as the batch's marker.
        String pricingRefusal = TaskCreateMapper.pricingRefusal(TaskCreateMapper.Fields.of(row, callerZone));
        if (pricingRefusal != null) {
            return pricingRefusal;
        }
        if (row.getClientId() != null) {
            if (clientRepository.findByIdAndProfileId(row.getClientId(), profileId).isEmpty()) {
                return "Client không hợp lệ";
            }
        }
        // QA VQ-16 — same rule as createTask (requirePickableManager); the message doubles as the batch's 1595 marker.
        String managerId = TaskCreateMapper.Fields.of(row, callerZone).pickedManagerId();
        if (managerId != null && !taskManagerResolver.canBeManager(managerId, workspaceId)) {
            return ErrorCode.TASK_MANAGER_INVALID.getMessage();
        }
        // Payroll period round A — same rule as createTask (1603/1604); the message doubles as the batch's marker.
        String periodId = TaskCreateMapper.Fields.of(row, callerZone).pickedPeriodId();
        if (periodId != null) {
            String periodReason = periodVerdicts.computeIfAbsent(periodId,
                    id -> java.util.Optional.ofNullable(taskPayrollPeriods.openOrReason(id, workspaceId))).orElse(null);
            if (periodReason != null) {
                return periodReason;
            }
        }
        // Video review R1 (V08) — same rule as createTask; the message doubles as the batch's 1363/1366 marker.
        ErrorCode folderRefusal = projectFolderRefusal(TaskCreateMapper.Fields.of(row, callerZone).pickedProjectFolderId(),
                row.getClientId(), workspaceId);
        if (folderRefusal != null) {
            return folderRefusal.getMessage();
        }
        if (row.getAssigneeId() != null) {
            if (!isAssignable(row.getAssigneeId(), workspaceId, profileId)) {
                return "Người được giao không thuộc Workspace này";
            }
            LocalDateTime taskDate = availabilityTime(rowDeadline);
            if (!availabilityCheckerService.isAvailable(workspaceId, row.getAssigneeId(), taskDate)) {
                // Nhánh này TRẢ VỀ chuỗi chứ không ném — đúng, đây là đường `skipInvalid` chấm điểm
                // từng dòng của lô. Chỉ đồng bộ lại thông điệp với `TASK_ASSIGNEE_UNAVAILABLE` và
                // với dòng ngay trên (vốn đã là tiếng Việt).
                return ErrorCode.TASK_ASSIGNEE_UNAVAILABLE.getMessage();
            }
        }
        return null;
    }

    /**
     * Video review R1 (V08): may a new task be created in this project subfolder? Null = yes (or no folder named). The folder
     * must be one of this workspace ({@code PROJECT_FOLDER_NOT_FOUND} otherwise — the same answer as a made-up id, so nothing
     * is probed) and of the task's own project ({@code PROJECT_FOLDER_CLIENT_MISMATCH}, the same rule as
     * {@link #setProjectFolder}); a task without a project cannot be in a subfolder. When folders become soft-deleted
     * (spec §2.3.1), a deleted folder belongs to the first branch.
     */
    private ErrorCode projectFolderRefusal(String folderId, Integer clientId, String workspaceId) {
        if (folderId == null) {
            return null;
        }
        java.util.Optional<ProjectFolder> folder = projectFolderRepository.findByIdAndWorkspaceId(folderId, workspaceId);
        if (folder.isEmpty()) {
            return ErrorCode.PROJECT_FOLDER_NOT_FOUND;
        }
        return folder.get().getClientId().equals(clientId) ? null : ErrorCode.PROJECT_FOLDER_CLIENT_MISMATCH;
    }

    private void sendAssignmentNotificationAndEmail(Task task, Workspace workspace) {
        try {
            User assignee = userRepository.findById(task.getAssigneeId()).orElse(null);
            // VX-E18: the agency's defaults for "Task assigned".
            boolean inApp = agencyNotificationDefaults.allows(workspace.getProfileId(),
                    AgencyNotificationEvent.TASK_ASSIGNED, AgencyNotificationChannel.IN_APP);
            boolean mail = agencyNotificationDefaults.allows(workspace.getProfileId(),
                    AgencyNotificationEvent.TASK_ASSIGNED, AgencyNotificationChannel.EMAIL);
            if (assignee != null && (inApp || mail)) {
                // Save notification — F12 retrofit (2/5), xem sendAssignmentEvent về saveAndFlush.
                Notification saved = notificationRepository.saveAndFlush(AgencyNotificationDefaults.quietIfInAppOff(
                        Notification.builder()
                        .userId(assignee.getId())
                        .type(NotificationType.TASK_ASSIGNED)
                        .taskId(task.getId())
                        // English (owner 2026-10-04); the email keeps its own template (sendTaskAssignedEmail).
                        .title(TITLE_ASSIGNED)
                        .body("You were assigned " + quoted(task.getTitle()) + " in " + workspace.getName() + ".")
                        .actorId(task.getAssignedById())
                        .build(), inApp));

                // Send email — qua cổng gác preference của F12, nội dung thư giữ nguyên.
                if (mail) {
                    notificationEmailGate.maybeSend(saved, email ->
                            emailService.sendTaskAssignedEmail(email, task.getTitle(), workspace.getName()));
                }
            }
        } catch (Exception e) {
            log.error("Failed to send task assignment notification/email for task {}", task.getId(), e);
        }
    }

    @Override
    @Transactional
    public TaskResponse updateTaskStatus(String callerUserId, String taskId, UpdateTaskStatusRequest request) {
        String newStatus = request.getStatus();
        if (!TaskStatusCatalog.isValidStatus(newStatus)) {
            throw new AppException(ErrorCode.TASK_INVALID_STATUS);
        }

        TaskAccessGuard.TaskContext ctx = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER);
        Task task = ctx.task();
        WorkspaceRole callerRole = ctx.callerRole();
        boolean isAdmin = ctx.isAdmin();

        // G2 (rule "workspace phải ACTIVE" × path D1): B1/C1/C2 đều check, riêng D1 bỏ trống — tức
        // task trong workspace đã soft-delete vẫn đổi trạng thái thoải mái. Đúng dạng lỗi rule × path.
        // F17 F: cùng chỗ, thêm khoá ghi theo gói — ô "đổi trạng thái" của bảng rule × path.
        Workspace workspace = loadActiveWorkspace(task);
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        // Spec v2 G4 (§6: "bất kỳ → Đang đợi giao — quản lý trả về hàng đợi") + §4/R3'/R4 — QA VQ-32: an ADMIN's
        // "Đang đợi giao" on a task that has an editor is the return to the queue (the editor, the assigner and the deadline
        // go), never a silent "Nhận task" that keeps the editor. Same domain operation as Unassign (returnToQueue, below).
        // An editor's pick still follows the assignee (C4): giving work back is the marketplace's Return, with its own rules.
        boolean returnsToQueue = isAdmin && TaskStatusCatalog.WAITING_FOR_ASSIGN.equals(newStatus)
                && task.getAssigneeId() != null;

        // C4 (rule "status ↔ assignee nhất quán" × path D1): 3 status ràng buộc với assignee không được
        // nhận thẳng từ request — suy lại từ assignee THẬT của task. D1 từng là path duy nhất bỏ trống
        // bất biến này (B1/B2/C1/C2 đều giữ), nên set "Đang đợi giao" cho task còn assignee, hoặc
        // "Nhận task" cho task trống, đều lọt. Derive chứ không reject: B1 vốn đã suy status từ assignee,
        // reject sẽ đẻ ra quy ước thứ hai và bắt client phải thu hồi trước rồi mới đổi được status.
        if (!returnsToQueue && TaskStatusCatalog.ASSIGNMENT_COUPLED.contains(newStatus)) {
            newStatus = TaskStatusCatalog.statusForAssignee(task.getAssigneeId());
        }
        // QA VQ-31 (R3'): the same return for a working task whose editor is gone ("assigneeId" is ON DELETE SET NULL, so a
        // deleted account leaves its task In progress with nobody on it) — the queue is the admin's only move for it besides
        // cancelling (R4 below), and the deadline it carries was that editor's.
        returnsToQueue = returnsToQueue || (isAdmin && TaskStatusCatalog.returnsToQueue(task.getStatus(), newStatus));

        // Spec v2 R9: task đã huỷ/lưu trữ không đi tiếp vào vòng duyệt, kể cả bằng tay — khôi phục (về sản xuất) rồi mới
        // duyệt tiếp, hai bước admin riêng. Không chặn thì menu/hàng loạt/MCP nhảy thẳng Đã huỷ → A2..A7 và bỏ lưu trữ luôn.
        // First, so a cancelled task answers "restore first" (AC21) before any rule about who may move it.
        if (isCancelledOrArchived(task) && TaskStatusCatalog.REVIEW_GROUP.contains(newStatus)) {
            throw new AppException(ErrorCode.TASK_ARCHIVED);
        }

        // Spec v2 §10 / R1 / R6 / T4 (W4): who may move this task where by hand — ONE guard for the status menu, a board
        // drag, the bulk bar and MCP, which all land here. T4 is read only for an editor: admins are never locked.
        boolean editorsLocked = !isAdmin && automationSwitches.t4(task.getWorkspaceId());
        // §9.4/R5: asked of the link itself (revoked by hand or expired counts as gone), and only when the guard needs it —
        // A6/A7; a move into A5 is a send (W3-A, below).
        boolean clientLinkLive = isAdmin && TaskStatusCatalog.CLIENT_REVIEW_GROUP.contains(newStatus)
                && !TaskStatusCatalog.REVIEW_A5.equals(newStatus)
                && !newStatus.equals(task.getStatus())
                && clientLinkLookup.hasLiveClientLink(task.getWorkspaceId(), task.getId());
        taskTransitionGuard.ensureManualMoveAllowed(new xyz.hustlytasker.task.util.TaskTransitionGuard.ManualMove(
                callerUserId, callerRole, task, newStatus, editorsLocked, manualPath(), clientLinkLive));

        // State machine check
        if (!taskTransitionGuard.canTransition(task.getStatus(), newStatus)) {
            throw new AppException(ErrorCode.TASK_INVALID_STATUS);
        }
        // Spec v2 R4: không người nhận ⇔ "Đang đợi giao". C4 ở trên đã lo 3 status ràng buộc; mọi đích khác (Đang thực
        // hiện, Quá hạn, Revision, A2..A7, Hoàn tất) trên task trống là lương không ai nhận và rơi khỏi mọi tổng — từ chối,
        // không derive: đổi ngầm đích admin đã chọn thành "Đang đợi giao" là nuốt mất thao tác. Huỷ thì vẫn được.
        if (task.getAssigneeId() == null
                && !TaskStatusCatalog.WAITING_FOR_ASSIGN.equals(newStatus)
                && !TaskStatusCatalog.CANCELLED_ANY.contains(newStatus)) {
            throw new AppException(ErrorCode.TASK_ASSIGNEE_REQUIRED);
        }
        // QA S3B-003: the task's own editor hands work in through the menu, a drag or MCP exactly as through the Submit
        // button — with something to review. (A manager's move is not a hand-in: `!isAdmin`, §10.)
        if (!isAdmin && TaskStatusCatalog.REVIEW_A2.equals(newStatus) && !TaskStatusCatalog.REVIEW_A2.equals(task.getStatus())) {
            taskTransitionGuard.ensureHasSubmission(task, request.getProductLink(), () -> taskSubmissionLookup.hasWorkToReview(task));
        }
        // Payroll period round A (§4.4/§6): in a LOCKED period a task neither enters nor leaves Completed, nor is cancelled or
        // reopened (1197) — its bonuses were computed on the snapshot. After the who-may/state-machine rules, before any write;
        // every path lands here (menu, drag, bulk bar, MCP, an admin's A5 send, the queue return).
        if (xyz.hustlytasker.task.util.TaskPayrollPeriods.guarded(task, newStatus)) {
            taskPayrollPeriods.ensureStatusMoveAllowed(task, newStatus);
        }

        // §10/§14: menu, kéo thả, hàng loạt, AI — cùng một đường. The request says drag or menu (null = menu ⇒ MANUAL);
        // hàng loạt/AI tự khai qua TaskStatusOrigin (and win over this).
        TaskStatusHistory.Trigger trigger = request.getVia() == UpdateTaskStatusRequest.Via.DRAG
                ? TaskStatusHistory.Trigger.DRAG : TaskStatusHistory.Trigger.MANUAL;

        if (returnsToQueue) {
            // G4 (QA VQ-31/32): one version-checked write, one history row (this move's trigger), the editor told after
            // commit. A closed task is refused like Unassign (restore / reopen it first: 1531 / 1548).
            Task queued = returnToQueue(callerUserId, task, workspace, request.getVersion(), trigger);
            return taskDeadlineFlags.apply(masked(callerUserId, queued, true));
        }

        // R3' (spec v2 Q5): chỉ Hoàn tất xoá hạn chót — Revision và A2..A7 giữ, trên mọi đường (menu, kéo thả, hàng loạt, MCP).
        // Đang đợi giao: xoá cùng người nhận ở returnToQueue (trên) — ở lại hàng đợi / mở lại task huỷ thì giữ.
        LocalDateTime newDeadline = task.getDeadline();
        if (TaskStatusCatalog.requiresNullDeadline(newStatus)) {
            newDeadline = null;
        }

        // Auto-archive cancelled tasks
        // Đọc trạng thái HIỆN TẠI (task.getStatus()) phải nhận cả 2 chính tả — CANCELLED_ANY, không
        // phải CANCELLED đơn lẻ — nếu không task di sản mang chính tả cũ ("Đã hủy") không bao giờ
        // được bỏ lưu trữ khi admin chuyển nó sang trạng thái khác (2026-08-25, phát hiện #2).
        boolean newIsArchived = task.getIsArchived();
        if (TaskStatusCatalog.CANCELLED.equals(newStatus)) {
            newIsArchived = true;
        } else if (TaskStatusCatalog.CANCELLED_ANY.contains(task.getStatus())) {
            newIsArchived = false;
        }

        // Bước 8 bước 4 (message #16, isUserDelivery): productLink là thứ editor "nộp" cùng lúc chuyển
        // Đang thực hiện → Revision — không có nó thì admin nhận task ở Revision mà không có gì để duyệt.
        // Bắt buộc ĐÚNG một transition này, không phải mọi lần đổi status (admin resume Revision → Đang
        // thực hiện, hay bất kỳ status khác, không đụng tới field này).
        // W4 (§10 "admins move freely"): it is the EDITOR's submission that needs the link — an admin dragging a card into
        // In Revisions carries none, and was refused for it although nothing was being submitted.
        String newProductLink = request.getProductLink() != null ? request.getProductLink() : task.getProductLink();
        boolean isDeliverySubmission = !isAdmin && TaskStatusCatalog.IN_PROGRESS.equals(task.getStatus())
                && TaskStatusCatalog.REVISION.equals(newStatus);
        if (isDeliverySubmission && (newProductLink == null || newProductLink.isBlank())) {
            throw new AppException(ErrorCode.TASK_PRODUCT_LINK_REQUIRED);
        }
        // §9.4 (V69): a link THIS move carries is its writer's — a manager's typed link survives the send, the editor's
        // own submission is replaced by the review link (and hidden from the client portal until then). No link, or the
        // same one again, keeps whoever wrote it before.
        boolean linkWritten = request.getProductLink() != null
                && !java.util.Objects.equals(stripToNull(request.getProductLink()), stripToNull(task.getProductLink()));
        ProductLinkSource linkSource = !linkWritten ? task.getProductLinkSource()
                : stripToNull(request.getProductLink()) == null ? null
                : isAdmin ? ProductLinkSource.MANAGER : ProductLinkSource.EDITOR;

        // (trigger: see above — the same for the queue return and every other move)
        Task updatedTask;
        if (isAdmin && TaskStatusCatalog.REVIEW_A5.equals(newStatus) && !newStatus.equals(task.getStatus())) {
            // §9.4 / R5 (W3-A): an admin's move into A5 — menu, drag, bulk, MCP — IS a send to the client. The review
            // module runs the one send chain in this transaction (client link with the finished cuts, "awaiting client"
            // mark, delivery-link rule, history row, guest emails after commit), or refuses when nothing has finished
            // processing. Editors never get here (R6: the guard refused them above).
            updatedTask = clientSender.sendOnStatusMove(callerUserId, task, request.getVersion(), newProductLink,
                    linkSource == ProductLinkSource.MANAGER,
                    TaskStatusChange.builder()
                            .trigger(TaskStatusOrigin.triggerOr(trigger))
                            .actorType(TaskStatusOrigin.actorTypeOr(TaskStatusHistory.ActorType.USER))
                            .actorUserId(callerUserId)
                            .build());
        } else {
            int updatedRows = taskRepository.casUpdateStatus(
                    taskId,
                    newStatus,
                    newDeadline,
                    newIsArchived,
                    newProductLink,
                    request.getVersion()
            );

            if (updatedRows == 0) {
                throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
            }
            if (linkWritten) {
                taskRepository.setProductLinkSource(taskId, linkSource);
            }
            if (isEditorDelivery(callerUserId, task, newStatus)) {
                // UX core-flow B4r (V101): the editor's own delivery carries its note onto the task, like the guided Submit.
                writeSubmitNote(taskId, request.getNotes(), callerUserId);
            }

            updatedTask = taskRepository.findById(taskId)
                    .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
            recordStatusChange(task, updatedTask, callerUserId, trigger);
        }

        // E1 (#58): audit nằm ở ĐÂY chứ không trong sendDeliveryOrStartEvents — method đó là
        // fire-and-forget nuốt mọi exception, đặt audit vào trong nghĩa là một lỗi email cũng làm mất
        // luôn dấu vết kiểm toán. Chỉ ghi khi thật sự CHUYỂN sang Hoàn tất, không ghi lại khi set
        // trùng status. wageVND vào log vì đây là mốc F13 · Payroll tính lương theo.
        if (TaskStatusCatalog.COMPLETED.equals(newStatus) && !TaskStatusCatalog.COMPLETED.equals(task.getStatus())) {
            AUDIT_LOG.info("event=TASK_COMPLETED userId={} taskId={} workspaceId={} assigneeId={} wageVND={}",
                    callerUserId, taskId, updatedTask.getWorkspaceId(), updatedTask.getAssigneeId(), updatedTask.getWageVND());
        }

        // F04-12 (audit half, E2 huỷ) — cùng nguyên tắc với E1 ngay trên: chỉ ghi khi thật sự CHUYỂN
        // sang Đã huỷ, không lặp lại khi set trùng status. "Trùng status" phải xét cả chính tả cũ
        // (CANCELLED_ANY) — nếu không, chuyển một task từ "Đã hủy" (cũ) sang "Đã huỷ" (mới, cùng ý
        // nghĩa) sẽ bị ghi audit TASK_CANCEL giả, như thể task vừa bị huỷ lần nữa.
        if (TaskStatusCatalog.CANCELLED.equals(newStatus) && !TaskStatusCatalog.CANCELLED_ANY.contains(task.getStatus())) {
            AUDIT_LOG.info("event=TASK_CANCEL userId={} taskId={} workspaceId={} assigneeId={}",
                    callerUserId, taskId, updatedTask.getWorkspaceId(), updatedTask.getAssigneeId());
        }

        sendDeliveryOrStartEvents(callerUserId, task, updatedTask, request.getNotes(), TaskStatusOrigin.triggerOr(trigger));

        // C1-mask: caller ở đây có thể là chính assignee (MEMBER tự đổi status task của mình) — họ
        // vẫn phải thấy credential của task họ đang làm, chỉ non-owner mới bị che. R2: money by VIEW_MONEY.
        return taskDeadlineFlags.apply(masked(callerUserId, updatedTask, isAdmin));
    }

    @Override
    @Transactional
    public TaskResponse restoreCancelledTask(String callerUserId, String taskId, Integer expectedVersion) {
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
        // R1 (W4): restoring reopens a closed task — the admin's own explicit action, never an AI's (the same line the guard
        // draws for update_task_status; MCP offers no restore tool). After the access check, so an outsider learns nothing.
        if (TaskStatusOrigin.triggerOr(TaskStatusHistory.Trigger.MANUAL) == TaskStatusHistory.Trigger.AI) {
            throw new AppException(ErrorCode.TASK_REOPEN_EXPLICIT_ONLY);
        }
        Workspace workspace = loadActiveWorkspace(task);
        // F17 F: khoá ghi theo gói — ô "khôi phục task đã huỷ".
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        // Điều kiện tiên quyết của E3 — chỉ khôi phục được task đang ở "đã huỷ" (CANCELLED_ANY, cả 2
        // chính tả). Task đã tồn tại và caller đã chứng minh quyền ADMIN, nên đây là lỗi nghiệp vụ rõ
        // ràng, không phải oracle IDOR. Trước 2026-08-25, dòng này dùng CANCELLED đơn lẻ nên đúng 1
        // task di sản (chính tả cũ) không bao giờ khôi phục được — admin bấm "khôi phục" và nhận
        // TASK_NOT_CANCELLED cho một task rõ ràng đang huỷ, chỉ vì chính tả trong DB khác chính tả
        // trong code.
        if (!TaskStatusCatalog.CANCELLED_ANY.contains(task.getStatus())) {
            throw new AppException(ErrorCode.TASK_NOT_CANCELLED);
        }

        // C4 — 2 nhánh của edge25/edge26 chính là helper dùng chung, không viết lại if/else ở đây.
        String restoredStatus = TaskStatusCatalog.statusForAssignee(task.getAssigneeId());
        // Payroll period round A (§4.4): no restore inside a LOCKED period (1197); CLOSED/OPEN allow it.
        if (xyz.hustlytasker.task.util.TaskPayrollPeriods.guarded(task, restoredStatus)) {
            taskPayrollPeriods.ensureStatusMoveAllowed(task, restoredStatus);
        }

        // Nghịch đảo của bất biến E2 (huỷ ⇒ isArchived=true): khôi phục ⇒ bỏ lưu trữ, nếu không task
        // sống lại nhưng vẫn vô hình với mọi danh sách lọc isArchived=false.
        // deadline giữ nguyên: R3' chỉ null hoá khi Hoàn tất (và khi gỡ người nhận — khôi phục không gỡ ai). Spec v2 §9.6 (W2):
        // khôi phục về Nhận task mà hạn đã qua ⇒ lượt quét hằng giờ kế tiếp đánh Quá hạn (C3 bật) — FE hỏi hạn mới trước
        // (TaskResponse.deadlinePassed, AC26); TaskDeadlineScheduler không báo lại cho một hạn chót đã báo.
        int updatedRows = taskRepository.casUpdateStatus(
                taskId,
                restoredStatus,
                task.getDeadline(),
                false,
                task.getProductLink(), // không đổi — khôi phục không đụng bài đã nộp trước khi huỷ
                expectedVersion
        );
        if (updatedRows == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }

        Task restored = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        recordStatusChange(task, restored, callerUserId, TaskStatusHistory.Trigger.MANUAL);

        AUDIT_LOG.info("event=TASK_RESTORE userId={} taskId={} workspaceId={} restoredStatus={}",
                callerUserId, taskId, restored.getWorkspaceId(), restoredStatus);

        if (restored.getAssigneeId() != null) {
            // §11 general rules (W5-A): English, the task to open, after commit, never the actor (an admin restoring their
            // own task), and a failed notice never undoes the restore (11-G3).
            try {
                taskStaffNotifier.send(List.of(xyz.hustlytasker.task.util.TaskStaffNotifier.Notice.builder()
                        .userId(restored.getAssigneeId())
                        .type(NotificationType.TASK_STATUS_CHANGED)
                        .title(TITLE_RESTORED)
                        .body(quoted(restored.getTitle()) + " in " + workspace.getName() + " was restored. It is now "
                                + staffLabel(restoredStatus) + ".")
                        .taskId(restored.getId())
                        .actorId(callerUserId)
                        .build()));
            } catch (RuntimeException e) {
                log.error("Failed to queue the restore notice for task {}", taskId, e);
            }
        }

        // ADMIN-only path (loadTaskForCaller ADMIN ở đầu method) — isOwner không còn ý nghĩa.
        return taskDeadlineFlags.apply(masked(callerUserId, restored, true));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TaskListItemResponse> getCancelledTasks(String callerUserId, String workspaceId, Pageable pageable) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        
        // CANCELLED_ANY (IN query), không phải CANCELLED đơn lẻ — xem javadoc của
        // findByWorkspaceIdAndStatusIn. Thiếu chỗ này thì task di sản chính tả cũ không hiện trong
        // màn hình "task đã huỷ" dù đang thật sự bị huỷ.
        Page<Task> tasks = taskRepository.findByWorkspaceIdAndStatusIn(workspaceId, TaskStatusCatalog.CANCELLED_ANY, pageable);
        xyz.hustlytasker.task.scope.MoneyVisibility money = moneyFor(callerUserId, workspaceId);
        return withRemovedMarkers(taskPayrollPeriods.withNames(workspaceId, tasks.map(task ->
                resourceListItem(callerUserId, TaskFieldMasker.mask(TaskListItemResponse.fromEntity(task), money)))));
    }

    /** Đã huỷ (cả hai chính tả) hoặc đang lưu trữ — hai cờ đi cùng nhau, kiểm cả hai cho row lệch. */
    private static boolean isCancelledOrArchived(Task task) {
        return Boolean.TRUE.equals(task.getIsArchived()) || TaskStatusCatalog.CANCELLED_ANY.contains(task.getStatus());
    }

    /** Giao / thu hồi task đã huỷ: từ chối, khôi phục trước (§4 "giữ người nhận để khôi phục", R9). */
    private static void requireNotCancelled(Task task) {
        if (isCancelledOrArchived(task)) {
            throw new AppException(ErrorCode.TASK_ARCHIVED);
        }
    }

    /**
     * R1/R6 (W4): assigning writes Nhận task and unassigning Đang đợi giao (C4) — on a Hoàn tất task that reopens
     * payroll-counted work, or strips the editor it is paid to, as a side effect. Refused on every path (single, bulk bar,
     * MCP): the admin reopens it with the status menu first, an explicit move, then reassigns.
     */
    private static void requireNotCompleted(Task task) {
        if (TaskStatusCatalog.COMPLETED.equals(task.getStatus())) {
            throw new AppException(ErrorCode.TASK_COMPLETED_REOPEN_FIRST);
        }
    }

    /**
     * Spec v2 §14: một dòng lịch sử cho mỗi lần status THẬT SỰ đổi (đặt lại đúng status cũ chỉ bump version, không phải
     * một bước chuyển). {@code defaultTrigger} là đường REST trực tiếp; hàng loạt/AI gọi vào đây qua proxy và tự khai
     * nguồn bằng {@link TaskStatusOrigin}.
     */
    private void recordStatusChange(Task before, Task after, String callerUserId, TaskStatusHistory.Trigger defaultTrigger) {
        if (java.util.Objects.equals(before.getStatus(), after.getStatus())) {
            return;
        }
        taskStatusRecorder.changed(TaskStatusChange.builder()
                .taskId(after.getId())
                .from(before.getStatus())
                .to(after.getStatus())
                .trigger(TaskStatusOrigin.triggerOr(defaultTrigger))
                .actorType(TaskStatusOrigin.actorTypeOr(TaskStatusHistory.ActorType.USER))
                .actorUserId(callerUserId)
                .build());
    }

    /**
     * Spec v2 §11 for a status move made here (status menu, drag, bulk, MCP, Start, Submit): who is told, and the task-level
     * event of the moment (W5-A). All notices of the move go in ONE send — after commit, once per person, never the actor
     * (11-G1..G3, StaffNotifier); a failure here is logged and never touches the move (it is in-memory work plus reads).
     *
     * <p>callerUserId là người THẬT SỰ gây ra thay đổi — trước đây method này không nhận nó nên phải lấy tạm assignedById
     * làm actorId của notification, tức ghi sai người trong lịch sử (F04-12). F04-12 cũng là lý do {@code notes} (admin gõ
     * kèm lúc đổi status) được gắn vào thông báo cho editor.
     */
    private void sendDeliveryOrStartEvents(String callerUserId, Task oldTask, Task newTask, String notes,
                                           TaskStatusHistory.Trigger trigger) {
        String newStatus = newTask.getStatus();
        String oldStatus = oldTask.getStatus();
        if (newStatus == null || newStatus.equals(oldStatus)) {
            return;
        }
        boolean fixConfirmed = isFixConfirmed(oldStatus, newStatus);
        try {
            // The events first, on their own: a notice that cannot be built must not cost the client message (W5-D).
            if (TaskStatusCatalog.COMPLETED.equals(newStatus)) {
                taskStatusNotices.publishCompleted(oldTask, newTask, callerUserId, trigger);
            } else if (fixConfirmed) {
                taskStatusNotices.publishFixConfirmed(newTask, oldStatus, newStatus, callerUserId, null, trigger, null);
            }
        } catch (RuntimeException e) {
            log.error("W5-A: could not publish the status event of task {} ({} -> {})", newTask.getId(), oldStatus,
                    newStatus, e);
        }
        try {
            Workspace workspace = workspaceRepository.findById(newTask.getWorkspaceId()).orElse(null);
            String workspaceName = workspace == null ? null : workspace.getName();
            String notesSuffix = xyz.hustlytasker.task.util.TaskStatusNotices.notesSuffix(notes);

            // W4: the three "the editor did something" notices go to the manager (§3: the assigner while still an active
            // member, else every OWNER/ADMIN — TaskManagerResolver; this also covers F05 A3's task claimed from the
            // market with no assigner). They are only true when the editor made the move — the Start/Submit buttons or
            // their own menu/drag. An admin moving the task there instead falls to the editor's notices below.
            boolean byTheEditor = callerUserId != null && callerUserId.equals(newTask.getAssigneeId());
            // A link this move carried (Submit, delivery by link) belongs in the manager's notice.
            String linkSuffix = newTask.getProductLink() != null
                    && !java.util.Objects.equals(oldTask.getProductLink(), newTask.getProductLink())
                    ? " Link: " + newTask.getProductLink() : "";
            String editorName = byTheEditor ? taskStatusNotices.nameOf(callerUserId) : null;
            String editor = editorName == null ? "The editor" : editorName;
            String inWorkspace = workspaceName == null ? "" : " in " + workspaceName;

            List<xyz.hustlytasker.task.util.TaskStaffNotifier.Notice> notices = new ArrayList<>();
            if (byTheEditor && TaskStatusCatalog.IN_PROGRESS.equals(newStatus)) {
                // The editor pressed Start (or moved their own task back to In progress).
                notices.addAll(managerNotices(newTask, callerUserId, NotificationType.TASK_STARTED, TITLE_STARTED,
                        editor + " started " + quoted(newTask.getTitle()) + inWorkspace + "." + notesSuffix,
                        false, AgencyNotificationEvent.TASK_STARTED));
            } else if (byTheEditor && TaskStatusCatalog.REVISION.equals(newStatus)
                    && TaskStatusCatalog.IN_PROGRESS.equals(oldStatus)) {
                // The legacy delivery by link (In progress → Revision): work waiting for internal review.
                notices.addAll(managerNotices(newTask, callerUserId, NotificationType.TASK_DELIVERED, TITLE_DELIVERED,
                        editor + " delivered " + quoted(newTask.getTitle()) + inWorkspace + " for review." + linkSuffix
                                + notesSuffix,
                        false, AgencyNotificationEvent.INTERNAL_REVIEW_REQUESTED));
            } else if (byTheEditor && TaskStatusCatalog.REVIEW_A2.equals(newStatus)) {
                // VX-E08 / W4 Submit: §11 row 1's manager notice ("Task moved → Submitted for review"), App + email —
                // the agency's "Internal review requested" row decides each channel.
                notices.addAll(managerNotices(newTask, callerUserId, NotificationType.TASK_STATUS_CHANGED, TITLE_SUBMITTED,
                        editor + " submitted " + quoted(newTask.getTitle()) + " for internal review. The task moved to "
                                + staffLabel(TaskStatusCatalog.REVIEW_A2) + "." + linkSuffix + notesSuffix,
                        true, AgencyNotificationEvent.INTERNAL_REVIEW_REQUESTED));
            } else if (TaskStatusCatalog.COMPLETED.equals(newStatus)) {
                // 11-11: the editor's "Congratulations" with the wage — the same notice as the review page's Hoàn tất.
                notices.addAll(taskStatusNotices.completed(newTask, workspaceName, callerUserId, notes));
            } else if (fixConfirmed) {
                // 11-5 / 11-10: the managers hear the fix is in; an editor moved by someone else hears that first.
                if (!byTheEditor) {
                    notices.addAll(taskStatusNotices.statusChanged(newTask, newStatus, callerUserId, notes));
                }
                notices.addAll(taskStatusNotices.fixConfirmed(newTask, newStatus, callerUserId, null, false));
            } else if (TaskStatusCatalog.REVIEW_A3.equals(newStatus) && !byTheEditor) {
                // 11-4 / AC6: an admin closed the internal feedback by hand — the editor, App + email.
                notices.addAll(taskStatusNotices.feedbackClosed(newTask, callerUserId, notes));
            } else if (TaskStatusCatalog.REVIEW_A5.equals(newStatus) && !byTheEditor) {
                // 11-6: an admin's move into A5 ran the send chain (which leaves the editor's notice to this path, for
                // the admin's note) — one notice per send.
                notices.addAll(taskStatusNotices.sentToClient(newTask, callerUserId, 1, notes));
            } else if (!byTheEditor) {
                // Any other move on the editor's task by someone else; never the actor (§11).
                notices.addAll(taskStatusNotices.statusChanged(newTask, newStatus, callerUserId, notes));
            }
            taskStatusNotices.send(notices);
        } catch (Exception e) {
            log.error("Failed to send status update notification/event", e);
        }
    }

    /** V3 / V6 — the fix round confirmed: A3 → A4 (internal) or A6 → A7 (the client's). */
    private static boolean isFixConfirmed(String fromStatus, String toStatus) {
        return toStatus != null && toStatus.equals(xyz.hustlytasker.task.util.TaskTransitionGuard.FIX_TARGET.get(fromStatus));
    }

    /** §3/§11: one notice per manager of the task, never the actor. */
    private List<xyz.hustlytasker.task.util.TaskStaffNotifier.Notice> managerNotices(
            Task task, String actorUserId, NotificationType type, String title, String body, boolean email,
            AgencyNotificationEvent matrixEvent) {
        return xyz.hustlytasker.task.util.TaskStaffNotifier
                .without(taskManagerResolver.managersOf(task), actorUserId).stream()
                .map(managerId -> xyz.hustlytasker.task.util.TaskStaffNotifier.Notice.builder()
                        .userId(managerId)
                        .type(type)
                        .title(title)
                        .body(body)
                        .taskId(task.getId())
                        .actorId(actorUserId)
                        .email(email)
                        .matrixEvent(matrixEvent)
                        .profileId(task.getProfileId())
                        .build())
                .toList();
    }

    private static String quoted(String text) {
        return xyz.hustlytasker.notification.service.StaffNoticeText.quoted(text);
    }

    private static String staffLabel(String status) {
        return xyz.hustlytasker.task.util.TaskStatusNotices.staffLabel(status);
    }

    // =========================================================================== Spec v2 §10: guided buttons (W4)

    // §11 notice titles of the editor's own moves — fixed strings the tests read back (English: owner 2026-10-04).
    static final String TITLE_STARTED = "Editor started the task";
    static final String TITLE_DELIVERED = "Editor delivered the task";
    static final String TITLE_SUBMITTED = "Task submitted for review";
    static final String TITLE_UNASSIGNED = "Task unassigned";
    static final String TITLE_ASSIGNED = "New task assigned to you";
    static final String TITLE_RESTORED = "Task restored";
    static final String TITLE_FIX_CONFIRMED = xyz.hustlytasker.task.util.TaskStatusNotices.TITLE_FIX_CONFIRMED;

    @Override
    @Transactional
    public TaskResponse startTask(String callerUserId, String taskId, Integer expectedVersion) {
        TaskAccessGuard.TaskContext ctx = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER);
        Task task = ctx.task();
        entitlementsService.assertWriteAllowed(loadActiveWorkspace(task).getProfileId());
        // Start gate (CONTRACT 2026-10-28): a repeated Start (double click, retry after a lost answer) is not a second
        // start — the editor's task already in progress answers as it is now: no move, no history row, no notice.
        if (isAlreadyStartedBy(callerUserId, task)) {
            return taskDeadlineFlags.apply(masked(callerUserId, task, ctx.isAdmin()));
        }
        // No T4 here, on purpose (§10/§18.4): Start is how a locked editor keeps working. Nor the Start gate: Start is how
        // the gate opens.
        taskTransitionGuard.ensureCanStart(callerUserId, task);

        Task started;
        try {
            started = guidedMove(task, TaskStatusCatalog.IN_PROGRESS, task.getProductLink(), expectedVersion, callerUserId);
        } catch (AppException e) {
            // Two Starts at once: the other one won the CAS (R7). If it is this editor's task now in progress, that IS
            // the outcome asked for — answer it (one history row: the winner's). Any other change stays a conflict.
            if (e.getErrorCode() != ErrorCode.TASK_VERSION_CONFLICT) {
                throw e;
            }
            Task now = taskRepository.findById(taskId).orElseThrow(() -> e);
            if (!isAlreadyStartedBy(callerUserId, now)) {
                throw e;
            }
            return taskDeadlineFlags.apply(masked(callerUserId, now, ctx.isAdmin()));
        }
        // The same side effects as the editor's own menu move to Đang thực hiện today: the manager hears about it.
        sendDeliveryOrStartEvents(callerUserId, task, started, null,
                TaskStatusOrigin.triggerOr(TaskStatusHistory.Trigger.GUIDED_BUTTON));
        return taskDeadlineFlags.apply(masked(callerUserId, started, ctx.isAdmin()));
    }

    /** The caller's own task, already In progress (and not archived) — what Start would make it. */
    private static boolean isAlreadyStartedBy(String callerUserId, Task task) {
        return task != null && callerUserId != null && callerUserId.equals(task.getAssigneeId())
                && TaskStatusCatalog.IN_PROGRESS.equals(task.getStatus()) && !Boolean.TRUE.equals(task.getIsArchived());
    }

    @Override
    @Transactional
    public TaskResponse submitTask(String callerUserId, String taskId, xyz.hustlytasker.task.dto.request.SubmitTaskRequest request) {
        TaskAccessGuard.TaskContext ctx = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER);
        Task task = ctx.task();
        entitlementsService.assertWriteAllowed(loadActiveWorkspace(task).getProfileId());
        taskTransitionGuard.ensureCanSubmit(callerUserId, ctx.callerRole(), task);

        // "Submit by link": the link is what the manager opens, so only http(s) — the same rule as the handoff links.
        String link = request.getProductLink() == null || request.getProductLink().isBlank() ? null : request.getProductLink().strip();
        if (link != null && !isHttpUrl(link)) {
            throw new AppException(ErrorCode.TASK_HANDOFF_LINK_INVALID);
        }
        // QA S3B-003: the Submit button asks what the status menu asks — a link, or work to review on the task.
        taskTransitionGuard.ensureHasSubmission(task, link, () -> taskSubmissionLookup.hasWorkToReview(task));
        if (link != null && !link.equals(stripToNull(task.getProductLink()))) {
            // §9.4 (V69): the editor's "submit by link" is their internal submission — the send replaces it with the
            // review link and the client portal never shows it. (An admin pressing Submit typed it as a manager.)
            // Before the move: its CAS is the R7 guard, and a lost CAS rolls this back with it.
            taskRepository.setProductLinkSource(task.getId(),
                    ctx.isAdmin() ? ProductLinkSource.MANAGER : ProductLinkSource.EDITOR);
        }
        // UX core-flow B4r (V101): the Submit's note goes on the task — and a Submit without one clears the last, so an old
        // note never reads as current. Before the move, like the link source above: a lost CAS rolls it back with it.
        writeSubmitNote(task.getId(), request.getNotes(), callerUserId);
        Task submitted = guidedMove(task, TaskStatusCatalog.REVIEW_A2, link != null ? link : task.getProductLink(),
                request.getVersion(), callerUserId);
        // The same side effects as today's move to A2 by the editor: the manager is told (with the link, if one came).
        sendDeliveryOrStartEvents(callerUserId, task, submitted, request.getNotes(),
                TaskStatusOrigin.triggerOr(TaskStatusHistory.Trigger.GUIDED_BUTTON));
        return taskDeadlineFlags.apply(masked(callerUserId, submitted, ctx.isAdmin()));
    }

    @Override
    @Transactional
    public TaskResponse confirmDocumentFix(String callerUserId, String taskId, Integer expectedVersion) {
        TaskAccessGuard.TaskContext ctx = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER);
        Task task = ctx.task();
        entitlementsService.assertWriteAllowed(loadActiveWorkspace(task).getProfileId());
        // A cut's notes live in the review module: video and parent tasks confirm per asset on the review page, which
        // resolves THOSE notes. Doing it here would be Confirm fix done without its side effect.
        if (task.getKind() != TaskKind.DOCUMENT) {
            throw new AppException(ErrorCode.TASK_NOT_DOCUMENT);
        }
        taskTransitionGuard.ensureCanConfirmFix(callerUserId, ctx.callerRole(), task);

        String target = xyz.hustlytasker.task.util.TaskTransitionGuard.FIX_TARGET.get(task.getStatus());
        // UX core-flow BE-FU (CO-20): the fix goes in as a new submission without a note, so the last submission's note no
        // longer reads as current — cleared like a Submit without a note (before the move: a lost CAS rolls it back with it).
        writeSubmitNote(task.getId(), null, callerUserId);
        Task fixed = guidedMove(task, target, task.getProductLink(), expectedVersion, callerUserId);
        int resolved = resolveOpenDocumentNotes(fixed, callerUserId);

        AUDIT_LOG.info("event=TASK_DOCUMENT_FIX_CONFIRMED userId={} taskId={} workspaceId={} toStatus={} notesResolved={}",
                callerUserId, taskId, fixed.getWorkspaceId(), target, resolved);
        // V3/V6 (11-5 / 11-10): the managers are told (in-app + email, the same notice as the review page's Confirm fix
        // done), and the moment is published for the client message (A6 → A7). Last step: written after commit.
        try {
            taskStatusNotices.publishFixConfirmed(fixed, task.getStatus(), target, callerUserId, null,
                    TaskStatusOrigin.triggerOr(TaskStatusHistory.Trigger.GUIDED_BUTTON), null);
            taskStatusNotices.send(taskStatusNotices.fixConfirmed(fixed, target, callerUserId, null, false));
        } catch (RuntimeException e) {
            log.error("W4: could not queue the fix-confirmed notice for task {}", taskId, e);
        }
        return taskDeadlineFlags.apply(masked(callerUserId, fixed, ctx.isAdmin()));
    }

    /**
     * One guided move: CAS on the caller's version (R7), deadline kept (R3' — none of these targets is Hoàn tất), one
     * history row with trigger GUIDED_BUTTON (§14) — an AI calling a button would still be recorded as the AI's.
     */
    private Task guidedMove(Task task, String target, String productLink, Integer expectedVersion, String callerUserId) {
        if (expectedVersion == null) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        // Payroll period round A: none of the guided targets is Completed or cancelled today — kept for whatever is added.
        if (xyz.hustlytasker.task.util.TaskPayrollPeriods.guarded(task, target)) {
            taskPayrollPeriods.ensureStatusMoveAllowed(task, target);
        }
        int updated = taskRepository.casUpdateStatus(task.getId(), target,
                TaskStatusCatalog.requiresNullDeadline(target) ? null : task.getDeadline(),
                Boolean.TRUE.equals(task.getIsArchived()), productLink, expectedVersion);
        if (updated == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        Task moved = taskRepository.findById(task.getId())
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        recordStatusChange(task, moved, callerUserId, TaskStatusHistory.Trigger.GUIDED_BUTTON);
        return moved;
    }

    /**
     * V3 on a document: the open remarks are resolved, as Confirm fix done resolves the open notes of a cut. Suggestions
     * stay: a suggested edit is closed by accepting or rejecting it, never by "done".
     */
    private int resolveOpenDocumentNotes(Task task, String callerUserId) {
        LocalDateTime now = LocalDateTime.now(clock);
        List<xyz.hustlytasker.task.entity.TaskDocumentComment> open = taskDocumentCommentRepository
                .findByWorkspaceIdAndTaskIdOrderByCreatedAtAsc(task.getWorkspaceId(), task.getId()).stream()
                .filter(c -> c.getParentId() == null
                        && xyz.hustlytasker.task.entity.TaskDocumentComment.COMMENT.equals(c.getKind())
                        && xyz.hustlytasker.task.entity.TaskDocumentComment.OPEN.equals(c.getStatus()))
                .toList();
        for (xyz.hustlytasker.task.entity.TaskDocumentComment note : open) {
            note.setStatus(xyz.hustlytasker.task.entity.TaskDocumentComment.RESOLVED);
            note.setResolvedById(callerUserId);
            note.setResolvedAt(now);
            note.setUpdatedAt(now);
        }
        if (!open.isEmpty()) {
            taskDocumentCommentRepository.saveAllAndFlush(open);
        }
        return open.size();
    }

    private static String stripToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /**
     * UX core-flow B4r — the editor's own delivery through the status menu, a drag or MCP: the task's editor moves it In
     * progress → Revision (the legacy delivery by link) or into Submitted for review — the same two moves that tell the
     * manager "delivered" / "submitted" (sendDeliveryOrStartEvents). A manager's move is not a submission and keeps the note.
     */
    private static boolean isEditorDelivery(String callerUserId, Task task, String newStatus) {
        if (callerUserId == null || !callerUserId.equals(task.getAssigneeId()) || newStatus.equals(task.getStatus())) {
            return false;
        }
        return TaskStatusCatalog.REVIEW_A2.equals(newStatus)
                || (TaskStatusCatalog.IN_PROGRESS.equals(task.getStatus()) && TaskStatusCatalog.REVISION.equals(newStatus));
    }

    /** B4r (V101): note, time and author together; a blank note clears all three. In the move's transaction. */
    private void writeSubmitNote(String taskId, String notes, String callerUserId) {
        String note = stripToNull(notes);
        taskRepository.setSubmitNote(taskId, note, note == null ? null : LocalDateTime.now(clock),
                note == null ? null : callerUserId);
    }

    private static boolean isHttpUrl(String link) {
        try {
            java.net.URI uri = new java.net.URI(link);
            String scheme = uri.getScheme();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) && uri.getHost() != null;
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }

    /** Where a free move comes from: bulk and AI declare themselves (TaskStatusOrigin); anything else is one person. */
    private static xyz.hustlytasker.task.util.TaskTransitionGuard.ManualPath manualPath() {
        return switch (TaskStatusOrigin.triggerOr(TaskStatusHistory.Trigger.MANUAL)) {
            case BULK -> xyz.hustlytasker.task.util.TaskTransitionGuard.ManualPath.BULK;
            case AI -> xyz.hustlytasker.task.util.TaskTransitionGuard.ManualPath.AI;
            default -> xyz.hustlytasker.task.util.TaskTransitionGuard.ManualPath.SINGLE;
        };
    }

    @Override
    @Transactional
    public TaskRawFootageResponse saveRawFootage(String callerUserId, String taskId, SaveHookGraphRequest request) {
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
        // F17 F: khoá ghi theo gói — ô "raw footage" của bảng rule × path.
        entitlementsService.assertWriteAllowed(loadActiveWorkspace(task).getProfileId());

        // B3: không có schema Zod hookGraphSchema gốc để dịch 1:1 (legacy validate cấu trúc node/edge
        // chi tiết) — chỉ validate tối thiểu ở tầng có thể kiểm chứng được: manualGraph không được null
        // hoặc rỗng. Body đã qua Spring/Jackson deserialize thành công trước khi tới đây, nên JSON
        // malformed đã bị chặn ở tầng đó (400 chung), không phải lỗi nghiệp vụ TASK_RAW_FOOTAGE_INVALID.
        if (request.getManualGraph() == null || request.getManualGraph().isEmpty()) {
            throw new AppException(ErrorCode.TASK_RAW_FOOTAGE_INVALID);
        }

        // A9: cột lưu String — service serialize Map -> JSON ở đây, deserialize ngược lại lúc trả response.
        String manualGraphJson = objectMapper.writeValueAsString(request.getManualGraph());

        TaskRawFootage saved = upsertRawFootage(taskId, manualGraphJson, request.getSourceFolderUrl());

        @SuppressWarnings("unchecked")
        Map<String, Object> manualGraphOut = objectMapper.readValue(saved.getManualGraph(), Map.class);
        return TaskRawFootageResponse.fromEntity(saved, manualGraphOut);
    }

    // Quan hệ 1-1 (UNIQUE INDEX "TaskRawFootage_taskId_key") — find-rồi-ghi có 1 khoảng race lý
    // thuyết giữa 2 request đầu tiên cùng gọi B3 cho 1 task chưa từng có row: cả 2 cùng thấy
    // findByTaskId rỗng, cùng insert, 1 trong 2 vi phạm unique index. displayType KHÔNG bị đụng ở
    // đây — nó thuộc luồng scan veloxMap tự động (RawFootageActions), ngoài phạm vi B3.
    private TaskRawFootage upsertRawFootage(String taskId, String manualGraphJson, String sourceFolderUrl) {
        return taskRawFootageRepository.findByTaskId(taskId)
                .map(existing -> {
                    existing.setManualGraph(manualGraphJson);
                    if (sourceFolderUrl != null) {
                        existing.setSourceFolderUrl(sourceFolderUrl);
                    }
                    return taskRawFootageRepository.save(existing);
                })
                .orElseGet(() -> {
                    try {
                        return taskRawFootageRepository.save(TaskRawFootage.builder()
                                .taskId(taskId)
                                .manualGraph(manualGraphJson)
                                .sourceFolderUrl(sourceFolderUrl)
                                .build());
                    } catch (DataIntegrityViolationException e) {
                        // Thua race: request khác vừa insert xong row cho task này. Đọc lại và update
                        // thay vì để lỗi 500 lộ ra cho request thứ 2 chỉ vì đến sau vài mili-giây.
                        TaskRawFootage existing = taskRawFootageRepository.findByTaskId(taskId)
                                .orElseThrow(() -> e);
                        existing.setManualGraph(manualGraphJson);
                        if (sourceFolderUrl != null) {
                            existing.setSourceFolderUrl(sourceFolderUrl);
                        }
                        return taskRawFootageRepository.save(existing);
                    }
                });
    }
}
