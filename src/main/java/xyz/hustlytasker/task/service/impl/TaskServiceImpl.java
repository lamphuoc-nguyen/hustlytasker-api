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
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskRawFootage;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.rank.MonthlyRankQuery;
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
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRateService;
import xyz.hustlytasker.common.fx.FxRates;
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
    // D1 (F13): port sang module payroll, sở hữu MonthlyRank thật — xem javadoc MonthlyRankQuery.
    private final MonthlyRankQuery monthlyRankQuery;
    // AF F4 (AF-16, Q-AF-8 = (a)): port sang payroll — sửa tiền task khi kỳ lương đã đóng. Unit test @InjectMocks không khai mock này
    // nhận null; updateTask chỉ gọi nó khi workspace có kỳ VÀ tiền thật sự đổi.
    private final xyz.hustlytasker.task.rank.PayrollCycleGateQuery payrollCycleGateQuery;
    private final xyz.hustlytasker.availability.service.AvailabilityCheckerService availabilityCheckerService;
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
    @Override
    @Transactional
    public TaskResponse createTask(String callerUserId, String workspaceId, CreateTaskRequest request) {
        // Rate limit check
        if (!rateLimitService.isTaskCreateAllowed(callerUserId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        // Verify caller is ADMIN+ in workspace
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);

        Workspace workspace = loadActiveWorkspace(workspaceId);
        // F17 E: khoá ghi theo gói (GRACE/LOCKED) — rule×path hàng "tạo task".
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        // Validate client if present
        if (request.getClientId() != null) {
            clientRepository.findByIdAndProfileId(request.getClientId(), workspace.getProfileId())
                    .orElseThrow(() -> new AppException(ErrorCode.TASK_CLIENT_INVALID));
        }

        if (request.getAssigneeId() != null) {
            workspaceMemberRepository.findByUserIdAndWorkspaceId(request.getAssigneeId(), workspaceId)
                    .orElseThrow(() -> new AppException(ErrorCode.TASK_ASSIGNEE_NOT_IN_WORKSPACE));
            
            LocalDateTime taskDate = request.getDeadline() != null ? request.getDeadline() : LocalDateTime.now(clock);
            if (!availabilityCheckerService.isAvailable(workspaceId, request.getAssigneeId(), taskDate)) {
                // Xem giải thích ở nhánh cùng loại trong `assignTask` — `IllegalArgumentException`
                // ở đây từng biến một lời từ chối nghiệp vụ thành 500.
                throw new AppException(ErrorCode.TASK_ASSIGNEE_UNAVAILABLE);
            }
        }

        // Build entity
        BigDecimal jobPriceUSD = request.getJobPriceUSD() != null ? request.getJobPriceUSD() : BigDecimal.ZERO;
        BigDecimal wageVND = request.getWageVND() != null ? request.getWageVND() : BigDecimal.ZERO;
        // HustlyTasker's rule: `value` IS the editor's pay (payroll counts it). A caller that sends only wageVND — the
        // create-task wizard — used to leave value at 0, and the editor's pay out of payroll.
        BigDecimal value = request.getValue() != null ? request.getValue() : wageVND;
        // No caller-side rate any more: the wizard's fixed 26078 and the server's fixed 25300 disagreed.
        BigDecimal exchangeRate = request.getExchangeRate() != null ? request.getExchangeRate() : currentUsdRate();
        Task.TaskBuilder builder = Task.builder()
                .title(request.getTitle().trim())
                .clientId(request.getClientId())
                .assigneeId(request.getAssigneeId())
                .deadline(request.getDeadline())
                .type(request.getType() != null ? request.getType() : "Short form")
                .kind(request.getKind() != null ? request.getKind() : TaskKind.MEDIA)
                .value(value)
                .jobPriceUSD(jobPriceUSD)
                .wageVND(wageVND)
                .exchangeRate(exchangeRate)
                .clientCurrency(BillingCurrency.USD.name())
                .clientPrice(jobPriceUSD)
                .editorCurrency(BillingCurrency.VND.name())
                .editorAmount(wageVND)
                .profitVND(TaskProfitCalculator.calculate(jobPriceUSD, exchangeRate, wageVND, value))
                .references(request.getReferences())
                .resources(request.getResources())
                .notesVi(request.getNotesVi())
                .notesEn(request.getNotesEn())
                .fileLink(request.getFileLink())
                .collectFilesLink(request.getCollectFilesLink())
                .workspaceId(workspaceId)
                .profileId(workspace.getProfileId())
                .isArchived(false)
                .isPenalized(false)
                .claimSource(ClaimSource.ADMIN)
                .version(0);

        // C4: status khởi tạo suy từ assignee qua đúng một helper dùng chung (B1/B2/C1/C2/D1) — và set
        // tường minh, không dựa vào DB default 'Đang thực hiện' (Phát hiện #3, checklist §2).
        builder.status(TaskStatusCatalog.statusForAssignee(request.getAssigneeId()));
        if (request.getAssigneeId() != null) {
            builder.claimedAt(LocalDateTime.now());
            builder.assignedById(callerUserId);
        }

        Task task = taskRepository.save(builder.build());

        // F04-12 (audit half): B1 tạo task chưa từng có dòng audit nào, khác F02/F03 log mọi thay đổi
        // vòng đời. Đặt NGOÀI khối fire-and-forget bên dưới — cùng lý do E1 (§7.6 HISTORY_CODE_REVIEWS):
        // 1 lần notification/email lỗi không được xoá luôn dấu vết kiểm toán việc tạo task.
        AUDIT_LOG.info("event=TASK_CREATE userId={} taskId={} workspaceId={} assigneeId={}",
                callerUserId, task.getId(), workspaceId, task.getAssigneeId());

        // Notify and email (fire-and-forget, try-catch)
        if (task.getAssigneeId() != null) {
            sendAssignmentNotificationAndEmail(task, workspace);
        }

        return TaskResponse.fromEntity(task);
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
        return TaskFieldMasker.mask(TaskResponse.fromEntity(updated), true, true);
    }

    @Override
    @Transactional
    public TaskResponse updateTask(String callerUserId, String taskId, UpdateTaskRequest request) {
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
        Workspace workspace = loadActiveWorkspace(task);
        // F17 E: khoá ghi theo gói.
        workspaceRepository.findById(task.getWorkspaceId())
                .ifPresent(w -> entitlementsService.assertWriteAllowed(w.getProfileId()));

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
        LocalDateTime deadline = Boolean.TRUE.equals(request.getClearDeadline())
                ? null
                : request.getDeadline() != null ? request.getDeadline() : task.getDeadline();
        // R3' (rule "deadline null khi Hoàn tất" × path sửa task): endpoint này không đổi status nên status hiện tại của
        // task là status hiệu lực — task đã Hoàn tất không được đặt lại deadline, kể cả qua đường sửa thông tin. Revision
        // thì nay GIỮ và SỬA được hạn như mọi trạng thái khác (spec v2 Q5). Derive chứ không reject, cùng lý do C4 ở D1:
        // luật thuộc về status, giữ ở một chỗ (TaskStatusCatalog) và mọi path áp lại.
        if (TaskStatusCatalog.requiresNullDeadline(task.getStatus())) {
            deadline = null;
        }
        String type = request.getType() != null ? request.getType() : task.getType();
        BigDecimal value = request.getValue() != null ? request.getValue() : task.getValue();
        BigDecimal jobPriceUSD = request.getJobPriceUSD() != null ? request.getJobPriceUSD() : task.getJobPriceUSD();
        BigDecimal wageVND = request.getWageVND() != null ? request.getWageVND() : task.getWageVND();
        BigDecimal exchangeRate = request.getExchangeRate() != null ? request.getExchangeRate() : task.getExchangeRate();
        BigDecimal profitVND = TaskProfitCalculator.calculate(jobPriceUSD, exchangeRate, wageVND, value);
        String references = request.getReferences() != null ? request.getReferences() : task.getReferences();
        String resources = request.getResources() != null ? request.getResources() : task.getResources();
        String notesVi = request.getNotesVi() != null ? request.getNotesVi() : task.getNotesVi();
        String notesEn = request.getNotesEn() != null ? request.getNotesEn() : task.getNotesEn();
        String fileLink = request.getFileLink() != null ? request.getFileLink() : task.getFileLink();
        String collectFilesLink = request.getCollectFilesLink() != null ? request.getCollectFilesLink() : task.getCollectFilesLink();

        // AF F4 (AF-16, Q-AF-8 = (a)): sau khi merge, trước CAS — so trên giá trị ĐÍCH nên FE gửi lại cả form với đúng số tiền cũ vẫn qua.
        requireMoneyEditableInPayrollCycle(workspace, task, value, jobPriceUSD, wageVND, exchangeRate);

        int updatedRows = taskRepository.casUpdateDetails(
                taskId, title, deadline, type, value, jobPriceUSD, wageVND, exchangeRate, profitVND,
                references, resources, notesVi, notesEn, fileLink, collectFilesLink,
                request.getVersion()
        );
        if (updatedRows == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }

        Task updated = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        // Caller đã được xác nhận ADMIN ở loadTaskForCaller — không mask, isOwner không còn ý nghĩa.
        return TaskFieldMasker.mask(TaskResponse.fromEntity(updated), true, true);
    }

    @Override
    @Transactional
    public TaskResponse updatePricing(String callerUserId, String taskId, UpdateTaskPricingRequest request) {
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
        Workspace workspace = loadActiveWorkspace(task);
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        BillingCurrency currency = BillingCurrency.of(request.getClientCurrency())
                .orElseThrow(() -> new AppException(ErrorCode.TASK_CURRENCY_UNSUPPORTED));
        BillingCurrency editorCurrency = request.getEditorCurrency() == null
                ? BillingCurrency.VND
                : BillingCurrency.of(request.getEditorCurrency())
                        .orElseThrow(() -> new AppException(ErrorCode.TASK_CURRENCY_UNSUPPORTED));
        BigDecimal clientPrice = request.getClientPrice().setScale(2, RoundingMode.HALF_UP);
        BigDecimal editorAmount = request.getEditorAmount().setScale(2, RoundingMode.HALF_UP);
        FxRates rates = null;

        // The quote unchanged (only the editor's pay edited) keeps the rate it was converted at — re-converting at
        // today's rate would move the client price and the profit without anyone touching them.
        BigDecimal quoted = task.getClientPrice() != null ? task.getClientPrice() : task.getJobPriceUSD();
        boolean sameQuote = currency.name().equals(task.getClientCurrency())
                && quoted != null && quoted.compareTo(clientPrice) == 0;
        BigDecimal jobPriceUSD;
        BigDecimal exchangeRate;
        if (sameQuote) {
            jobPriceUSD = task.getJobPriceUSD();
            exchangeRate = task.getExchangeRate();
        } else {
            rates = fxRateService.current();
            exchangeRate = rates.vnd(BillingCurrency.USD);
            jobPriceUSD = currency == BillingCurrency.USD
                    ? clientPrice
                    : clientPrice.multiply(rates.vnd(currency)).divide(exchangeRate, 2, RoundingMode.HALF_UP);
        }
        // The editor's pay in dong — what payroll counts. Same rule as the quote: an unchanged agreement keeps the dong
        // amount it was converted to; dong itself is taken as is.
        BigDecimal agreed = task.getEditorAmount() != null ? task.getEditorAmount()
                : (task.getWageVND() != null ? task.getWageVND() : task.getValue());
        boolean samePay = editorCurrency.name().equals(task.getEditorCurrency())
                && agreed != null && agreed.compareTo(editorAmount) == 0;
        BigDecimal editorVND;
        if (editorCurrency == BillingCurrency.VND) {
            editorVND = editorAmount.setScale(0, RoundingMode.HALF_UP);
        } else if (samePay && task.getWageVND() != null) {
            editorVND = task.getWageVND();
        } else {
            if (rates == null) {
                rates = fxRateService.current();
            }
            editorVND = editorAmount.multiply(rates.vnd(editorCurrency)).setScale(0, RoundingMode.HALF_UP);
        }
        BigDecimal profitVND = TaskProfitCalculator.calculate(jobPriceUSD, exchangeRate, editorVND, editorVND);

        requireMoneyEditableInPayrollCycle(workspace, task, editorVND, jobPriceUSD, editorVND, exchangeRate);

        int updatedRows = taskRepository.casUpdatePricing(taskId, currency.name(), clientPrice,
                editorCurrency.name(), editorAmount, jobPriceUSD, exchangeRate, editorVND, profitVND, request.getVersion());
        if (updatedRows == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        AUDIT_LOG.info("event=TASK_PRICING userId={} taskId={} workspaceId={} clientCurrency={} editorCurrency={}",
                callerUserId, taskId, task.getWorkspaceId(), currency.name(), editorCurrency.name());

        Task updated = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        return TaskFieldMasker.mask(TaskResponse.fromEntity(updated), true, true);
    }

    /** VND per US dollar right now; the calculator's fallback if the rate service has nothing (a bare test mock). */
    private BigDecimal currentUsdRate() {
        BigDecimal rate = fxRateService.usdToVnd();
        return rate != null ? rate : TaskProfitCalculator.DEFAULT_EXCHANGE_RATE;
    }

    /**
     * AF F4 (AF-16, Q-AF-8 = (a)) — sửa tiền task khi kỳ lương của workspace đã đóng. Payroll tính lương/thưởng SỐNG từ {@code Task.value}
     * ({@code TaskRepository.sumValueByAssigneeIdForStatuses}), nên sửa sau khi chốt thưởng/trả lương làm bảng lương lệch số đã trả. Bulk
     * update đi qua chính method này, nên lô và lẻ cùng một luật (hệ cũ từng lệch đúng chỗ này).
     *
     * <p>Chỉ hỏi khi một trong bốn cột tiền THẬT SỰ đổi (so {@code compareTo}, không {@code equals}: 100 và 100.00 là cùng số tiền) và
     * workspace có kỳ ({@code cycleMonth/cycleYear}) — không kỳ thì không có gì để đóng.
     */
    private void requireMoneyEditableInPayrollCycle(Workspace workspace, Task task, BigDecimal value, BigDecimal jobPriceUSD,
                                                    BigDecimal wageVND, BigDecimal exchangeRate) {
        boolean moneyChanges = moneyDiffers(task.getValue(), value) || moneyDiffers(task.getJobPriceUSD(), jobPriceUSD)
                || moneyDiffers(task.getWageVND(), wageVND) || moneyDiffers(task.getExchangeRate(), exchangeRate);
        if (!moneyChanges || workspace.getCycleMonth() == null || workspace.getCycleYear() == null) {
            return;
        }
        payrollCycleGateQuery.moneyEditClosure(workspace.getId(), workspace.getCycleMonth(), workspace.getCycleYear(), task.getAssigneeId())
                .ifPresent(closure -> {
                    throw new AppException(closure == xyz.hustlytasker.task.rank.PayrollCycleGateQuery.Closure.CYCLE_LOCKED
                            ? ErrorCode.PAYROLL_CYCLE_LOCKED
                            : ErrorCode.TASK_ASSIGNEE_ALREADY_PAID);
                });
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

        for (int i = 0; i < request.getRows().size(); i++) {
            CreateTaskBatchRequest.Row row = request.getRows().get(i);
            String reason = validateRow(row, workspaceId, workspace.getProfileId());
            if (reason != null) {
                if (Boolean.TRUE.equals(request.getSkipInvalid())) { // OC D7: null (trường vắng) = false
                    skipped.add(TaskBatchResultResponse.SkippedRow.builder()
                            .rowIndex(i)
                            .reason(reason)
                            .build());
                    continue;
                } else {
                    throw new AppException(ErrorCode.TASK_BATCH_ROW_INVALID);
                }
            }

            // Build entity
            BigDecimal rowJobPriceUSD = row.getJobPriceUSD() != null ? row.getJobPriceUSD() : BigDecimal.ZERO;
            BigDecimal rowWageVND = row.getWageVND() != null ? row.getWageVND() : BigDecimal.ZERO;
            // Same rules as createTask: value is the editor's pay, the rate comes from FxRateService.
            BigDecimal rowValue = row.getValue() != null ? row.getValue() : rowWageVND;
            BigDecimal rowExchangeRate = row.getExchangeRate() != null ? row.getExchangeRate() : currentUsdRate();
            Task.TaskBuilder builder = Task.builder()
                    .title(row.getTitle().trim())
                    .clientId(row.getClientId())
                    .assigneeId(row.getAssigneeId())
                    .deadline(row.getDeadline())
                    .type(row.getType() != null ? row.getType() : "Short form")
                    .kind(row.getKind() != null ? row.getKind() : TaskKind.MEDIA)
                    .value(rowValue)
                    .jobPriceUSD(rowJobPriceUSD)
                    .wageVND(rowWageVND)
                    .exchangeRate(rowExchangeRate)
                    .clientCurrency(BillingCurrency.USD.name())
                    .clientPrice(rowJobPriceUSD)
                    .editorCurrency(BillingCurrency.VND.name())
                    .editorAmount(rowWageVND)
                    .profitVND(TaskProfitCalculator.calculate(rowJobPriceUSD, rowExchangeRate, rowWageVND, rowValue))
                    .notesVi(row.getNotesVi())
                    .notesEn(row.getNotesEn())
                    .collectFilesLink(row.getCollectFilesLink())
                    .workspaceId(workspaceId)
                    .profileId(workspace.getProfileId())
                    .isArchived(false)
                    .isPenalized(false)
                    .claimSource(ClaimSource.ADMIN)
                    .version(0);

            // C4: cùng helper với B1 — 2 đường tạo task không được suy status theo 2 cách khác nhau.
            builder.status(TaskStatusCatalog.statusForAssignee(row.getAssigneeId()));
            if (row.getAssigneeId() != null) {
                builder.claimedAt(LocalDateTime.now());
                builder.assignedById(callerUserId);
            }

            Task task = taskRepository.save(builder.build());
            taskIds.add(task.getId());

            // Notify and email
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
                filter = new TaskListFilter(java.util.Set.of(), false, filter.kinds());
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
        return tasks.map(task -> {
            TaskListItemResponse res = TaskListItemResponse.fromEntity(task);
            return TaskFieldMasker.mask(res, isAdmin, callerUserId);
        });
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
        return found.map(task -> TaskFieldMasker.mask(TaskListItemResponse.fromEntity(task), isAdmin, callerUserId));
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
        boolean isOwner = callerUserId.equals(ctx.task().getAssigneeId());
        return TaskFieldMasker.mask(TaskResponse.fromEntity(ctx.task()), ctx.isAdmin(), isOwner);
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
        if (profileId == null) {
            return List.of();
        }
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
        workspaceMemberRepository.findByUserIdAndWorkspaceId(assigneeId, task.getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.TASK_ASSIGNEE_NOT_IN_WORKSPACE));
        
        String latestRank = monthlyRankQuery.latestRankFor(assigneeId, task.getWorkspaceId());
        if (latestRank != null && "D".equalsIgnoreCase(latestRank)) {
            throw new AppException(ErrorCode.TASK_ASSIGNEE_RANK_BLOCKED);
        }

        LocalDateTime taskDate = task.getDeadline() != null ? task.getDeadline() : LocalDateTime.now(clock);
        if (!availabilityCheckerService.isAvailable(task.getWorkspaceId(), assigneeId, taskDate)) {
            // P1 Giai đoạn E. Trước đây `IllegalArgumentException` ⇒ không handler ⇒ **500**: một
            // lời từ chối nghiệp vụ bình thường ("người này đang bận") hiện ra với client như sự cố
            // máy chủ. Cùng khuôn hai guard ngay trên (TASK_ASSIGNEE_NOT_IN_WORKSPACE / _RANK_BLOCKED).
            throw new AppException(ErrorCode.TASK_ASSIGNEE_UNAVAILABLE);
        }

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
        
        Task updatedTask = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        // R4: giao lại có thể kéo status về "Nhận task" — đó cũng là một lần đổi status (§14).
        recordStatusChange(task, updatedTask, callerUserId, TaskStatusHistory.Trigger.ASSIGNMENT);

        // F04-12 (audit half): C1 giao task — trước ngoài fire-and-forget bên dưới, cùng lý do B1/E1.
        AUDIT_LOG.info("event=TASK_ASSIGN userId={} taskId={} workspaceId={} assigneeId={} previousAssigneeId={}",
                callerUserId, taskId, updatedTask.getWorkspaceId(), assigneeId, oldAssigneeId);

        sendAssignmentEvent(updatedTask, workspace, oldAssigneeId);
        return TaskResponse.fromEntity(updatedTask);
    }

    @Override
    @Transactional
    public TaskResponse unassignTask(String callerUserId, String taskId, Integer expectedVersion) {
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();

        Workspace workspace = loadActiveWorkspace(task);
        // F17 F: khoá ghi theo gói — ô "thu hồi task".
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        String oldAssigneeId = task.getAssigneeId();
        if (oldAssigneeId == null) {
            return TaskResponse.fromEntity(task);
        }
        // §4 "Đã hủy: giữ người nhận để khôi phục" — thu hồi task đã huỷ là mất người đó và để lại row lưu trữ không khôi phục được.
        requireNotCancelled(task);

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
        recordStatusChange(task, updatedTask, callerUserId, TaskStatusHistory.Trigger.ASSIGNMENT);

        // F04-12 (audit half): C2 thu hồi — trước khối fire-and-forget bên dưới, cùng lý do B1/C1/E1.
        // Early-return ở trên (oldAssigneeId == null) đã lọc trường hợp no-op, nên tới đây chắc chắn có
        // thay đổi thật để ghi.
        AUDIT_LOG.info("event=TASK_UNASSIGN userId={} taskId={} workspaceId={} previousAssigneeId={}",
                callerUserId, taskId, updatedTask.getWorkspaceId(), oldAssigneeId);

        try {
            notificationRepository.save(Notification.builder()
                    .userId(oldAssigneeId)
                    .type(NotificationType.TASK_UNASSIGNED)
                    .title("Thu hồi task")
                    .body("Bạn đã bị thu hồi task: " + updatedTask.getTitle() + " trong workspace " + workspace.getName())
                    .actorId(callerUserId)
                    .build());
        } catch (Exception e) {
            log.error("Failed to send task unassignment notification for task {}", taskId, e);
        }

        return TaskResponse.fromEntity(updatedTask);
    }


    private void sendAssignmentEvent(Task task, Workspace workspace, String oldAssigneeId) {
        try {
            // Gửi thông báo hủy giao cho Editor cũ
            if (oldAssigneeId != null && !oldAssigneeId.equals(task.getAssigneeId())) {
                notificationRepository.save(Notification.builder()
                        .userId(oldAssigneeId)
                        .type(NotificationType.TASK_UNASSIGNED)
                        .title("Thu hồi task")
                        .body("Bạn đã bị thu hồi task: " + task.getTitle() + " trong workspace " + workspace.getName())
                        .actorId(task.getAssignedById())
                        .build());
            }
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
                        .title("Bạn được giao task mới")
                        .body("Bạn đã được giao task: " + task.getTitle() + " trong workspace " + workspace.getName())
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

    private String validateRow(CreateTaskBatchRequest.Row row, String workspaceId, String profileId) {
        if (row.getTitle() == null || row.getTitle().trim().isEmpty()) {
            return "Title is required";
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
        if (row.getExchangeRate() != null && row.getExchangeRate().compareTo(BigDecimal.ZERO) < 0) {
            return "exchangeRate không được âm";
        }
        if (row.getClientId() != null) {
            if (clientRepository.findByIdAndProfileId(row.getClientId(), profileId).isEmpty()) {
                return "Client không hợp lệ";
            }
        }
        if (row.getAssigneeId() != null) {
            if (workspaceMemberRepository.findByUserIdAndWorkspaceId(row.getAssigneeId(), workspaceId).isEmpty()) {
                return "Người được giao không thuộc Workspace này";
            }
            LocalDateTime taskDate = row.getDeadline() != null ? row.getDeadline() : LocalDateTime.now(clock);
            if (!availabilityCheckerService.isAvailable(workspaceId, row.getAssigneeId(), taskDate)) {
                // Nhánh này TRẢ VỀ chuỗi chứ không ném — đúng, đây là đường `skipInvalid` chấm điểm
                // từng dòng của lô. Chỉ đồng bộ lại thông điệp với `TASK_ASSIGNEE_UNAVAILABLE` và
                // với dòng ngay trên (vốn đã là tiếng Việt).
                return ErrorCode.TASK_ASSIGNEE_UNAVAILABLE.getMessage();
            }
        }
        return null;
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
                        .title("Bạn được giao task mới")
                        .body("Bạn đã được giao task: " + task.getTitle() + " trong workspace " + workspace.getName())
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
        entitlementsService.assertWriteAllowed(loadActiveWorkspace(task).getProfileId());

        // C4 (rule "status ↔ assignee nhất quán" × path D1): 3 status ràng buộc với assignee không được
        // nhận thẳng từ request — suy lại từ assignee THẬT của task. D1 từng là path duy nhất bỏ trống
        // bất biến này (B1/B2/C1/C2 đều giữ), nên set "Đang đợi giao" cho task còn assignee, hoặc
        // "Nhận task" cho task trống, đều lọt. Derive chứ không reject: B1 vốn đã suy status từ assignee,
        // reject sẽ đẻ ra quy ước thứ hai và bắt client phải thu hồi trước rồi mới đổi được status.
        if (TaskStatusCatalog.ASSIGNMENT_COUPLED.contains(newStatus)) {
            newStatus = TaskStatusCatalog.statusForAssignee(task.getAssigneeId());
        }

        // Security check on terminal state transition
        if (TaskStatusCatalog.TERMINAL.contains(task.getStatus()) && !isAdmin) {
            throw new AppException(ErrorCode.TASK_ADMIN_ONLY_STATUS);
        }
        taskTransitionGuard.ensureCallerAllowed(callerUserId, callerRole, task, newStatus);

        // State machine check
        if (!taskTransitionGuard.canTransition(task.getStatus(), newStatus)) {
            throw new AppException(ErrorCode.TASK_INVALID_STATUS);
        }

        // Spec v2 R9: task đã huỷ/lưu trữ không đi tiếp vào vòng duyệt, kể cả bằng tay — khôi phục (về sản xuất) rồi mới
        // duyệt tiếp, hai bước admin riêng. Không chặn thì menu/hàng loạt/MCP nhảy thẳng Đã huỷ → A2..A7 và bỏ lưu trữ luôn.
        if (isCancelledOrArchived(task) && TaskStatusCatalog.REVIEW_GROUP.contains(newStatus)) {
            throw new AppException(ErrorCode.TASK_ARCHIVED);
        }
        // Spec v2 R4: không người nhận ⇔ "Đang đợi giao". C4 ở trên đã lo 3 status ràng buộc; mọi đích khác (Đang thực
        // hiện, Quá hạn, Revision, A2..A7, Hoàn tất) trên task trống là lương không ai nhận và rơi khỏi mọi tổng — từ chối,
        // không derive: đổi ngầm đích admin đã chọn thành "Đang đợi giao" là nuốt mất thao tác. Huỷ thì vẫn được.
        if (task.getAssigneeId() == null
                && !TaskStatusCatalog.WAITING_FOR_ASSIGN.equals(newStatus)
                && !TaskStatusCatalog.CANCELLED_ANY.contains(newStatus)) {
            throw new AppException(ErrorCode.TASK_ASSIGNEE_REQUIRED);
        }

        // R3' (spec v2 Q5): chỉ Hoàn tất xoá hạn chót — Revision và A2..A7 giữ, trên mọi đường (menu, kéo thả, hàng loạt, MCP).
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
        String newProductLink = request.getProductLink() != null ? request.getProductLink() : task.getProductLink();
        boolean isDeliverySubmission = TaskStatusCatalog.IN_PROGRESS.equals(task.getStatus())
                && TaskStatusCatalog.REVISION.equals(newStatus);
        if (isDeliverySubmission && (newProductLink == null || newProductLink.isBlank())) {
            throw new AppException(ErrorCode.TASK_PRODUCT_LINK_REQUIRED);
        }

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

        Task updatedTask = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        // §10/§14: menu, kéo thả, hàng loạt, AI — cùng một đường. Request chưa nói được menu hay kéo thả ⇒ MANUAL;
        // hàng loạt/AI tự khai qua TaskStatusOrigin.
        recordStatusChange(task, updatedTask, callerUserId, TaskStatusHistory.Trigger.MANUAL);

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

        sendDeliveryOrStartEvents(callerUserId, task, updatedTask, request.getNotes());

        TaskResponse res = TaskResponse.fromEntity(updatedTask);
        // C1-mask: caller ở đây có thể là chính assignee (MEMBER tự đổi status task của mình) — họ
        // vẫn phải thấy credential của task họ đang làm, chỉ non-owner mới bị che.
        boolean isOwner = callerUserId.equals(updatedTask.getAssigneeId());
        return TaskFieldMasker.mask(res, isAdmin, isOwner);
    }

    @Override
    @Transactional
    public TaskResponse restoreCancelledTask(String callerUserId, String taskId, Integer expectedVersion) {
        Task task = loadTaskForCaller(callerUserId, taskId, WorkspaceRole.ADMIN).task();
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

        // Nghịch đảo của bất biến E2 (huỷ ⇒ isArchived=true): khôi phục ⇒ bỏ lưu trữ, nếu không task
        // sống lại nhưng vẫn vô hình với mọi danh sách lọc isArchived=false.
        // deadline giữ nguyên: R3' chỉ null hoá khi Hoàn tất (và khi gỡ người nhận — khôi phục không gỡ ai), và 2 status
        // khôi phục đều không nằm trong OVERDUE_ELIGIBLE nên deadline quá khứ cũng không bị cron đánh "Quá hạn" ngay.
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
            try {
                notificationRepository.save(Notification.builder()
                        .userId(restored.getAssigneeId())
                        .type(NotificationType.TASK_STATUS_CHANGED)
                        .title("Task được khôi phục")
                        .body("Task: " + restored.getTitle() + " trong workspace " + workspace.getName()
                                + " đã được khôi phục, trạng thái hiện tại: " + restoredStatus)
                        .actorId(callerUserId)
                        .build());
            } catch (Exception e) {
                log.error("Failed to send task restore notification for task {}", taskId, e);
            }
        }

        // ADMIN-only path (loadTaskForCaller ADMIN ở đầu method) — isOwner không còn ý nghĩa.
        return TaskFieldMasker.mask(TaskResponse.fromEntity(restored), true, true);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TaskListItemResponse> getCancelledTasks(String callerUserId, String workspaceId, Pageable pageable) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        
        // CANCELLED_ANY (IN query), không phải CANCELLED đơn lẻ — xem javadoc của
        // findByWorkspaceIdAndStatusIn. Thiếu chỗ này thì task di sản chính tả cũ không hiện trong
        // màn hình "task đã huỷ" dù đang thật sự bị huỷ.
        Page<Task> tasks = taskRepository.findByWorkspaceIdAndStatusIn(workspaceId, TaskStatusCatalog.CANCELLED_ANY, pageable);
        return tasks.map(task -> {
            TaskListItemResponse res = TaskListItemResponse.fromEntity(task);
            return TaskFieldMasker.mask(res, true);
        });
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

    // callerUserId là người THẬT SỰ gây ra thay đổi — trước đây method này không nhận nó nên phải lấy
    // tạm assignedById làm actorId của notification, tức ghi sai người trong lịch sử (F04-12).
    private void sendDeliveryOrStartEvents(String callerUserId, Task oldTask, Task newTask, String notes) {
        try {
            String newStatus = newTask.getStatus();
            String oldStatus = oldTask.getStatus();
            if (newStatus.equals(oldStatus)) {
                return;
            }
            // F04-12: "notes" của UpdateTaskStatusRequest trước đây không được đọc ở đâu cả — admin
            // gõ feedback (vd. trả task về Đang thực hiện) nhưng editor không bao giờ thấy nội dung đó.
            // Gắn vào cuối body của MỌI nhánh dưới đây (không chỉ nhánh "khác"), vì notes có thể đi
            // kèm bất kỳ lần đổi status nào, không riêng gì admin resume.
            String notesSuffix = (notes != null && !notes.isBlank()) ? " Ghi chú: " + notes : "";

            Workspace workspace = workspaceRepository.findById(newTask.getWorkspaceId()).orElse(null);
            if (workspace == null) {
                return;
            }

            // 1. Editor starts task
            if (TaskStatusCatalog.IN_PROGRESS.equals(newStatus)) {
                String title = "Editor bắt đầu thực hiện task";
                String body = "Editor đã bắt đầu thực hiện task: " + newTask.getTitle() + " trong workspace " + workspace.getName() + notesSuffix;
                if (newTask.getAssignedById() != null) {
                    notificationRepository.save(Notification.builder()
                            .userId(newTask.getAssignedById())
                            .type(NotificationType.TASK_STARTED)
                            .title(title)
                            .body(body)
                            .actorId(callerUserId)
                            .build());
                } else {
                    // F05 A3: task claim từ phiên chợ không có assignedById (không ai "giao" cả) — trước
                    // bản vá này nhánh này im lặng bỏ qua toàn bộ, tái diễn đúng lỗ hổng F04-7 qua cửa
                    // mới. Báo cho mọi ADMIN/OWNER của workspace thay vì im lặng.
                    taskAdminNotifier.notifyAdmins(workspace.getId(), NotificationType.TASK_STARTED, title, body, callerUserId);
                }
            }
            // 2. Editor delivers task
            else if (TaskStatusCatalog.REVISION.equals(newStatus) && TaskStatusCatalog.IN_PROGRESS.equals(oldStatus)) {
                String title = "Editor đã nộp sản phẩm";
                String body = "Editor đã nộp sản phẩm cho task: " + newTask.getTitle() + " trong workspace " + workspace.getName() + notesSuffix;
                if (newTask.getAssignedById() != null) {
                    notificationRepository.save(Notification.builder()
                            .userId(newTask.getAssignedById())
                            .type(NotificationType.TASK_DELIVERED)
                            .title(title)
                            .body(body)
                            .actorId(callerUserId)
                            .build());
                } else {
                    // F05 A3: cùng lý do nhánh 1.
                    taskAdminNotifier.notifyAdmins(workspace.getId(), NotificationType.TASK_DELIVERED, title, body, callerUserId);
                }
            }
            // VX-E08: the editor submitted a version for internal review. Since a finished upload no longer moves the
            // task by itself, this is the moment the manager hears about it (the same people the upload used to tell).
            else if (TaskStatusCatalog.REVIEW_A2.equals(newStatus)) {
                // VX-E18: "Internal review requested" is in-app only; the agency may have switched it off.
                if (!agencyNotificationDefaults.allows(workspace.getProfileId(),
                        AgencyNotificationEvent.INTERNAL_REVIEW_REQUESTED, AgencyNotificationChannel.IN_APP)) {
                    return;
                }
                String title = "Editor đã gửi bản để duyệt";
                String body = "Editor đã gửi bản mới của task: " + newTask.getTitle() + " để duyệt nội bộ." + notesSuffix;
                if (newTask.getAssignedById() != null) {
                    if (!newTask.getAssignedById().equals(callerUserId)) {
                        notificationRepository.save(Notification.builder()
                                .userId(newTask.getAssignedById())
                                .type(NotificationType.TASK_STATUS_CHANGED)
                                .taskId(newTask.getId())
                                .title(title)
                                .body(body)
                                .actorId(callerUserId)
                                .build());
                    }
                } else {
                    taskAdminNotifier.notifyAdmins(workspace.getId(), NotificationType.TASK_STATUS_CHANGED, title, body, callerUserId);
                }
            }
            // 3. E1 hoàn tất (#57): báo cho editor kèm tiền công. Ở lại trong D1 chứ không tách endpoint
            // riêng như E3 — caller thật sự tự chọn đích "Hoàn tất", guard terminal đã có sẵn, thêm
            // đường hoàn tất thứ hai chỉ tạo thêm bề mặt rule × path.
            else if (TaskStatusCatalog.COMPLETED.equals(newStatus)) {
                // VX-E18: the agency's defaults for "Task completed" — in-app and email each.
                boolean inApp = agencyNotificationDefaults.allows(workspace.getProfileId(),
                        AgencyNotificationEvent.TASK_COMPLETED, AgencyNotificationChannel.IN_APP);
                boolean mail = agencyNotificationDefaults.allows(workspace.getProfileId(),
                        AgencyNotificationEvent.TASK_COMPLETED, AgencyNotificationChannel.EMAIL);
                if (newTask.getAssigneeId() != null && (inApp || mail)) {
                    // F12 retrofit (3/5), xem sendAssignmentEvent về saveAndFlush.
                    Notification saved = notificationRepository.saveAndFlush(AgencyNotificationDefaults.quietIfInAppOff(
                            Notification.builder()
                            .userId(newTask.getAssigneeId())
                            .type(NotificationType.TASK_STATUS_CHANGED)
                            .taskId(newTask.getId())
                            .title("Task đã hoàn tất")
                            .body("Task: " + newTask.getTitle() + " trong workspace " + workspace.getName()
                                    + " đã được duyệt hoàn tất." + notesSuffix)
                            .actorId(callerUserId)
                            .build(), inApp));

                    // Cổng email tự resolve userId → email, nên lời gọi userRepository.findById ở đây
                    // không còn cần nữa — một lượt tra ít đi, và địa chỉ dùng để gửi luôn là địa chỉ
                    // mà chính cổng đã kiểm.
                    if (mail) {
                        notificationEmailGate.maybeSend(saved, email ->
                                emailService.sendTaskCompletedEmail(email, newTask.getTitle(),
                                        workspace.getName(), newTask.getWageVND()));
                    }
                }
            }
            // 4. Other status changes
            else {
                if (newTask.getAssigneeId() != null) {
                    notificationRepository.save(Notification.builder()
                            .userId(newTask.getAssigneeId())
                            .type(NotificationType.TASK_STATUS_CHANGED)
                            .title("Trạng thái task đã thay đổi")
                            .body("Trạng thái task: " + newTask.getTitle() + " đã thay đổi sang " + newStatus + notesSuffix)
                            .actorId(callerUserId)
                            .build());
                }
            }
        } catch (Exception e) {
            log.error("Failed to send status update notification/event", e);
        }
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
