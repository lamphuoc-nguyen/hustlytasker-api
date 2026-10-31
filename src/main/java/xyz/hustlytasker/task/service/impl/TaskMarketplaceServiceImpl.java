package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.service.TaskMarketplaceService;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskAdminNotifier;
import xyz.hustlytasker.task.util.TaskFieldMasker;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusOrigin;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class TaskMarketplaceServiceImpl implements TaskMarketplaceService {

    // Cùng logger nghiệp vụ với TaskServiceImpl/WorkspaceServiceImpl — mọi thay đổi vòng đời task
    // đáng kiểm toán ghi về một chỗ (F04-12 convention).
    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    // A5/E1 note 2: cửa sổ trả task về phiên chợ. A9 chốt: hardcode hằng số (không mở property riêng),
    // cùng khuôn MARKETPLACE_TOGGLE_LIMIT_PER_HOUR/isTaskCreateAllowed đã hardcode trong RateLimitService.
    private static final Duration RETURN_WINDOW = Duration.ofMinutes(10);

    private final xyz.hustlytasker.task.resource.TaskResourceService taskResources;
    private final TaskRepository taskRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final RateLimitService rateLimitService;
    private final TaskAccessGuard taskAccessGuard;
    private final TaskAdminNotifier taskAdminNotifier;
    // A9: Clock.systemDefaultZone() bean (ClockConfig) — làm "now" tiêm được, test dùng Clock.fixed(...)
    // thay vì Thread.sleep cho cửa sổ 10 phút (F4).
    private final Clock clock;
    private final EntitlementsService entitlementsService;
    // Spec v2 §14: claim/return move the status (Đang đợi giao <-> Nhận task) — one history row each, same transaction.
    private final TaskStatusRecorder taskStatusRecorder;
    // Video review R2 (SPEC.md §3.2): money in these payloads follows the caller's VIEW_MONEY.
    private final xyz.hustlytasker.task.scope.ViewScopeResolver viewScopeResolver;
    // UX core-flow D13: the removed-member marker (a pool task's Manager may have left). Optional so the unit test that
    // builds this service by hand keeps its constructor; unset there = no marker (false/null, as before).
    private xyz.hustlytasker.task.util.TaskPeople taskPeople;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTaskPeople(xyz.hustlytasker.task.util.TaskPeople taskPeople) {
        this.taskPeople = taskPeople;
    }

    // Start gate (V107): a claimed task is the caller's own, not started yet — while the workspace requires Start, the claim
    // answers it without content like GET /tasks/{id} would. Optional for the same reason as taskPeople (unset = no gate).
    private xyz.hustlytasker.task.util.StartGate startGate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStartGate(xyz.hustlytasker.task.util.StartGate startGate) {
        this.startGate = startGate;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TaskListItemResponse> getMarketplaceTasks(String callerUserId, String workspaceId, Pageable pageable) {
        // Cùng pattern getTasks (TaskServiceImpl, B4): 1 query vừa guard MEMBER+ vừa cho biết caller có
        // phải admin không (B5 mask), tránh query WorkspaceMember 2 lần.
        WorkspaceMember member = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (!member.getRole().isAtLeast(WorkspaceRole.MEMBER)) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }

        Workspace workspace = taskAccessGuard.loadActiveWorkspace(workspaceId);
        // AF A3 (N44 (4)): đường đọc này kiểm member thẳng (không qua WorkspaceAccessService) nên tự hỏi khoá LOCKED.
        entitlementsService.assertStaffAccessAllowed(workspace.getProfileId());

        // C1 (message #14): marketplaceOpen=false ⇒ danh sách RỖNG, không phải lỗi. Agency invites (V109): the same for someone
        // in the folder through an assignment.
        if (!Boolean.TRUE.equals(workspace.getMarketplaceOpen()) || member.seesOnlyAssignedTasks()) {
            return Page.empty(pageable);
        }

        // C3: WHERE workspaceId tường minh (legacy có getWorkspacePrisma scope sẵn, bản Spring không có
        // tương đương). status=WAITING_FOR_ASSIGN cùng lý do R5 (row legacy mồ côi assignee qua ON
        // DELETE SET NULL vẫn có thể mang status khác "Đang đợi giao").
        Page<Task> tasks = taskRepository.findMarketplaceTasks(workspaceId, TaskStatusCatalog.WAITING_FOR_ASSIGN, pageable);
        // R2: an open task's pay and price follow VIEW_MONEY (nobody's own yet: no assignee).
        xyz.hustlytasker.task.scope.MoneyVisibility money = viewScopeResolver.money(callerUserId, workspaceId);
        Page<TaskListItemResponse> page = tasks.map(task -> {var response=TaskFieldMasker.mask(TaskListItemResponse.fromEntity(task), money);taskResources.fill(response,callerUserId);return response;});
        return taskPeople == null ? page : taskPeople.markAll(page);
    }

    @Override
    @Transactional
    public TaskResponse claimTask(String callerUserId, String taskId, Integer expectedVersion) {
        // A7: chống 1 editor script spam claim để giành task — kiểm TRƯỚC khi làm bất cứ gì khác, đúng
        // vị trí isTaskCreateAllowed của B1/B2 F04.
        if (!rateLimitService.isTaskClaimAllowed(callerUserId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        TaskAccessGuard.TaskContext ctx = taskAccessGuard.loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER);
        Task task = ctx.task();

        // note 1: check marketplaceOpen TRONG transaction (đọc lại đây, không phải giá trị đã đọc
        // trước khi mở transaction) — chống TOCTOU giữa lúc đọc và lúc CAS ghi.
        Workspace workspace = taskAccessGuard.loadActiveWorkspace(task.getWorkspaceId());
        // AF A2.3 (OPEN_ITEMS N44 (3)): nhận việc từ chợ là đường GHI (đổi assignee) — cùng khoá ghi với assignTask.
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        if (!Boolean.TRUE.equals(workspace.getMarketplaceOpen())) {
            throw new AppException(ErrorCode.TASK_MARKETPLACE_CLOSED);
        }

        // Round A2 (owner Q6, 2026-10-12): rank grading is gone — claim no longer checks a rank (A8's rank D guard removed).

        // A2: CAS 4 điều kiện (version + assigneeId IS NULL + isArchived=false + status=Đang đợi giao).
        // 0 row ⇒ umbrella TASK_ALREADY_CLAIMED (khớp message #32, gộp chung mọi lý do task không còn
        // claim được nữa — đúng 1 khối alt của diagram gốc).
        LocalDateTime now = LocalDateTime.now(clock);
        int updatedRows = taskRepository.casClaim(
                taskId,
                callerUserId,
                // C4 — suy status từ assignee qua helper, không truyền hằng số thẳng. Cùng giá trị
                // ("Nhận task") nhưng đi đúng một cửa với B1/C1/C2/D1/E3 và với returnTask, nên nếu
                // luật status↔assignee đổi thì không có path nào bị bỏ quên.
                TaskStatusCatalog.statusForAssignee(callerUserId),
                ClaimSource.MARKET,
                now,
                expectedVersion,
                TaskStatusCatalog.WAITING_FOR_ASSIGN
        );
        if (updatedRows == 0) {
            throw new AppException(ErrorCode.TASK_ALREADY_CLAIMED);
        }

        taskRepository.enableProperties(taskId,new String[]{"ASSIGNEE"});
        Task claimed = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        recordStatusChange(task, claimed, callerUserId);

        AUDIT_LOG.info("event=TASK_CLAIM userId={} taskId={} workspaceId={}",
                callerUserId, taskId, claimed.getWorkspaceId());

        // A3(a): assignedById=null (tự claim, không ai "giao") ⇒ báo cho MỌI ADMIN/OWNER của workspace
        // thay vì im lặng bỏ qua (đúng lỗ hổng F04-7 tái diễn qua cửa mới nếu không sửa).
        // Không còn try/catch: notifyAdmins nay chỉ publish event, việc ghi Notification chạy ở
        // AFTER_COMMIT trong transaction riêng (xem TaskAdminNotifier). Bọc try/catch quanh lời gọi
        // ghi thẳng như bản cũ là bọc hờ — save() ném ra thì transaction claim đã rollback-only, nuốt
        // exception xong vẫn chết lúc commit.
        // English like every other status notice in the bell (spec v2 §11, owner rule 2026-10-04 — W7).
        // QA VQ-16: to the task's manager (TaskManagerResolver) — the Manager picked at creation when there is one; a task
        // without one has no assigner after the claim either, so that is still every active OWNER/ADMIN (A3).
        taskAdminNotifier.notifyManagers(claimed, NotificationType.TASK_CLAIMED,
                "Task claimed from the marketplace",
                "\"" + claimed.getTitle() + "\" was claimed from the marketplace in " + workspace.getName() + ".",
                callerUserId);

        // Start gate: the caller now holds the task, not started — while the workspace requires Start, no content in the answer.
        if (startGate != null && startGate.isLocked(callerUserId, ctx.callerRole(), claimed)) {
            var locked = xyz.hustlytasker.task.util.StartGate.lockedView(claimed);
            return taskPeople == null ? locked : taskPeople.mark(locked);
        }
        // D2: claim thành công ⇒ caller LÀ assignee ngay trong transaction này ⇒ framePassword/frameUsername và tiền công
        // của chính họ hiện ra (A11). R2: client money by VIEW_MONEY.
        var response=TaskFieldMasker.mask(TaskResponse.fromEntity(claimed),
                viewScopeResolver.money(callerUserId, claimed.getWorkspaceId()), ctx.isAdmin());
        taskResources.fill(response,callerUserId);
        return taskPeople == null ? response : taskPeople.mark(response);
    }

    @Override
    @Transactional
    public TaskResponse returnTask(String callerUserId, String taskId, Integer expectedVersion) {
        TaskAccessGuard.TaskContext ctx = taskAccessGuard.loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER);
        Task task = ctx.task();

        // Thêm ngoài diagram, cùng lý do B2/D1: workspace phải ACTIVE.
        Workspace workspace = taskAccessGuard.loadActiveWorkspace(task.getWorkspaceId());
        // AF A2.3: trả việc về chợ cũng là đường GHI — cùng khoá ghi với unassignTask.
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        // E1: caller phải LÀ assignee hiện tại — đây không phải đường của admin (admin đã có C2/unassign).
        if (!callerUserId.equals(task.getAssigneeId())) {
            throw new AppException(ErrorCode.TASK_NOT_ASSIGNEE);
        }
        // A5 (chốt, không còn là khuyến nghị): chỉ claimSource=MARKET được trả về phiên chợ — task do
        // admin giao (claimSource=ADMIN) cũng có claimedAt nhưng phải nhờ admin thu hồi qua C2.
        if (task.getClaimSource() != ClaimSource.MARKET) {
            throw new AppException(ErrorCode.TASK_RETURN_NOT_ALLOWED);
        }
        // Cùng luật với casClaim (A2), chỉ soi từ đầu bên kia: task đã huỷ (isArchived=true) hoặc đã
        // rời "Nhận task" thì không còn là "task vừa nhận từ chợ" để mà trả về. Diagram không liệt kê
        // 2 điều kiện này trong khối alt của returnTask, nhưng A2 đã phải thêm đúng chúng cho claim vì
        // cùng một lý do — bỏ trống ở đây là để lại nguyên dạng lỗi rule × path mà cả F04 lẫn F05 tồn
        // tại để chặn. Chi tiết 2 kịch bản hỏng dữ liệu: xem comment casReturn.
        if (Boolean.TRUE.equals(task.getIsArchived())
                || !TaskStatusCatalog.ASSIGNED.equals(task.getStatus())) {
            throw new AppException(ErrorCode.TASK_RETURN_STATE_INVALID);
        }
        // note 2: quá 10 phút kể từ claimedAt thì từ chối.
        LocalDateTime now = LocalDateTime.now(clock);
        if (task.getClaimedAt() == null || task.getClaimedAt().plus(RETURN_WINDOW).isBefore(now)) {
            throw new AppException(ErrorCode.TASK_RETURN_WINDOW_EXPIRED);
        }

        // A4 chốt "dùng lại casAssign nguyên si" — nay SỬA: casReturn riêng. Giá trị ĐÍCH vẫn khớp
        // từng field với C2 unassignTask (casUnassign) đúng như A4 phân tích (assigneeId=null, status=Đang đợi giao,
        // claimSource=ADMIN, claimedAt=null, assignedById=null, và — spec v2 R3' — deadline=null); cái khác là phần WHERE. casAssign chỉ
        // so id+version, đủ cho C2 (admin thu hồi) nhưng không đủ cho đường editor tự lái — 3 guard ở
        // trên phải có bản sao atomic trong CAS, đúng cách F3 làm cho marketplaceOpen của claim.
        // statusForAssignee(callerUserId) = "Nhận task" là trạng thái BẮT BUỘC hiện tại, statusForAssignee(null)
        // = "Đang đợi giao" là trạng thái đích — một helper C4 cho cả hai đầu, không string literal.
        int updatedRows = taskRepository.casReturn(
                taskId,
                TaskStatusCatalog.statusForAssignee(null),
                ClaimSource.ADMIN,
                callerUserId,
                TaskStatusCatalog.statusForAssignee(callerUserId),
                expectedVersion
        );
        if (updatedRows == 0) {
            // Tới đây thì 3 guard trên đã pass với dữ liệu vừa đọc ⇒ 0 row nghĩa là có thao tác khác
            // chen vào giữa lần đọc và câu UPDATE này (đổi version, huỷ task, hoặc đổi status).
            // "Tải lại rồi thử lại" là hướng dẫn đúng cho cả 3.
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }

        Task returned = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        recordStatusChange(task, returned, callerUserId);

        AUDIT_LOG.info("event=TASK_RETURN userId={} taskId={} workspaceId={}",
                callerUserId, taskId, returned.getWorkspaceId());

        // E2: task claim từ chợ không có assignedById (A3) ⇒ báo cho MỌI ADMIN/OWNER, cùng helper D1.
        // Cùng lý do nhánh claim: publish event, ghi thật ở AFTER_COMMIT. QA VQ-16: the task's manager, as for the claim.
        taskAdminNotifier.notifyManagers(returned, NotificationType.TASK_RETURNED,
                "Task returned to the marketplace",
                "\"" + returned.getTitle() + "\" was returned to the marketplace in " + workspace.getName() + ".",
                callerUserId);

        // Caller vừa trả task ⇒ không còn là assignee ⇒ không còn thấy tiền công / credential của nó (R2: money by VIEW_MONEY).
        var response=TaskFieldMasker.mask(TaskResponse.fromEntity(returned),
                viewScopeResolver.money(callerUserId, returned.getWorkspaceId()), ctx.isAdmin());
        taskResources.fill(response,callerUserId);
        return taskPeople == null ? response : taskPeople.mark(response);
    }

    /** Spec v2 §14 — cùng khuôn {@code TaskServiceImpl.recordStatusChange}; AI (MCP claim/return) tự khai qua TaskStatusOrigin. */
    private void recordStatusChange(Task before, Task after, String callerUserId) {
        if (java.util.Objects.equals(before.getStatus(), after.getStatus())) {
            return;
        }
        taskStatusRecorder.changed(TaskStatusChange.builder()
                .taskId(after.getId())
                .from(before.getStatus())
                .to(after.getStatus())
                .trigger(TaskStatusOrigin.triggerOr(TaskStatusHistory.Trigger.MARKETPLACE))
                .actorType(TaskStatusOrigin.actorTypeOr(TaskStatusHistory.ActorType.USER))
                .actorUserId(callerUserId)
                .build());
    }
}
