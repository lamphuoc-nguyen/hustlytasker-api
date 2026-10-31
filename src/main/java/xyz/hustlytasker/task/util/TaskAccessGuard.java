package xyz.hustlytasker.task.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.util.function.BooleanSupplier;

import static xyz.hustlytasker.tenant.entity.WorkspaceStatus.ACTIVE;

// F05 C: trước đây 2 guard này là private trong TaskServiceImpl. TaskMarketplaceServiceImpl (F05,
// package riêng nhưng cùng module task) cần đúng logic IDOR-generic đó cho list/claim/return — tách
// ra thành component dùng chung thay vì chép lại lần 2, đúng nguyên tắc "một luật một chỗ" mà chính
// checklist F05 §0 yêu cầu ("Tái dùng nguyên hạ tầng F04, không viết lại"). Hành vi giữ nguyên 100%,
// chỉ đổi chỗ ở — không đổi 1 dòng logic so với bản gốc trong TaskServiceImpl.
@Component
@RequiredArgsConstructor
public class TaskAccessGuard {

    private final TaskRepository taskRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceRepository workspaceRepository;
    private final EntitlementsService entitlementsService;

    public record TaskContext(Task task, WorkspaceRole callerRole, boolean isAdmin) {
    }

    // G3 (IDOR): mọi endpoint /tasks/{taskId} phải trả về CÙNG một response cho "taskId không tồn tại"
    // và "task có thật nhưng thuộc workspace khác" — cặp mã lỗi khác nhau là oracle dò được taskId thật.
    // Role không đủ thì MỚI trả TASK_ACCESS_DENIED: lúc ấy caller đã chứng minh mình ở trong workspace
    // nên biết task tồn tại là thông tin nghiệp vụ hợp lệ, không phải rò rỉ (đúng chuẩn F03-6).
    public TaskContext loadTaskForCaller(String callerUserId, String taskId, WorkspaceRole minRole) {
        return staffAllowed(resolveContext(taskRepository, workspaceMemberRepository, callerUserId, taskId, minRole));
    }

    /**
     * {@link #loadTaskForCaller} for a claim: a pool task stays in reach while the marketplace is closed, so claimTask can answer
     * TASK_MARKETPLACE_CLOSED and refuse it. The list an editor clicked may be older than the switch.
     */
    public TaskContext loadTaskToClaim(String callerUserId, String taskId) {
        return staffAllowed(resolve(taskRepository, workspaceMemberRepository, callerUserId, taskId, WorkspaceRole.MEMBER, true));
    }

    private TaskContext staffAllowed(TaskContext ctx) {
        // AF A3 (N44 (4), D-AF-4): guard này đọc WorkspaceMember thẳng (không qua WorkspaceAccessService) nên phải tự hỏi khoá
        // LOCKED — sau kiểm quyền/IDOR, trước mọi thứ khác. Workspace không có dòng (mock ở unit test) ⇒ bỏ qua, xem
        // WorkspaceAccessServiceImpl. Hai chỗ gọi resolveContext tĩnh (TaskServiceImpl, TaskSyncServiceImpl) tự hỏi khoá riêng.
        workspaceRepository.findById(ctx.task().getWorkspaceId()).map(Workspace::getProfileId)
                .ifPresent(entitlementsService::assertStaffAccessAllowed);
        return ctx;
    }

    /**
     * Bản static của cùng một guard, nhận repository qua tham số. Lý do tồn tại: {@code TaskServiceImpl}
     * cũng cần đúng logic này nhưng KHÔNG nhận được {@code TaskAccessGuard} qua constructor — 8 test
     * file của lớp đó dùng {@code @InjectMocks}, thêm một dependency mới sẽ null-hoá nó ở mọi test chưa
     * khai báo {@code @Mock} tương ứng, và tệ hơn: chúng sẽ phải mock đi chính phần logic IDOR mà hiện
     * tại chúng đang kiểm thật.
     *
     * <p>Trước 2026-08-21 giải pháp là chép nguyên method sang cả 2 lớp. Đó là bản sao thứ hai của
     * đúng cái guard mà một lần lệch nhau là thành lỗ hổng IDOR — cặp 404/403 này phải giống nhau
     * TỪNG mã lỗi ở mọi endpoint, nếu không nó thành oracle dò `taskId` có thật. Bản static giữ một
     * nguồn sự thật duy nhất mà không đụng vào constructor của bên nào.
     */
    public static TaskContext resolveContext(TaskRepository taskRepository,
                                             WorkspaceMemberRepository workspaceMemberRepository,
                                             String callerUserId,
                                             String taskId,
                                             WorkspaceRole minRole) {
        return resolve(taskRepository, workspaceMemberRepository, callerUserId, taskId, minRole, false);
    }

    private static TaskContext resolve(TaskRepository taskRepository,
                                       WorkspaceMemberRepository workspaceMemberRepository,
                                       String callerUserId,
                                       String taskId,
                                       WorkspaceRole minRole,
                                       boolean poolAlwaysOpen) {
        Task task = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));

        // workspaceId có thể null (FK ON DELETE SET NULL — task mồ côi sau hard-delete): coi như
        // không ai truy cập được, cùng response với task không tồn tại.
        WorkspaceMember member = task.getWorkspaceId() == null
                ? null
                : workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, task.getWorkspaceId()).orElse(null);
        if (member == null) {
            throw new AppException(ErrorCode.TASK_NOT_FOUND);
        }
        if (!member.getRole().isAtLeast(minRole)) {
            throw new AppException(ErrorCode.TASK_ACCESS_DENIED);
        }
        boolean admin = isAdmin(member.getRole());
        // Editor scope: a MEMBER sees the tasks assigned to them and, while the marketplace is open, its pool (unassigned,
        // waiting to be claimed) — nothing else in the workspace, as on HustlyTasker. Another editor's task answers exactly
        // like a task that doesn't exist, so its id can't be probed. Every task-scoped read and write funnels through here.
        if (!admin && !isVisibleToMember(task, callerUserId, member,
                () -> poolAlwaysOpen || isMarketplaceOpen(workspaceMemberRepository, task.getWorkspaceId()))) {
            throw new AppException(ErrorCode.TASK_NOT_FOUND);
        }
        return new TaskContext(task, member.getRole(), admin);
    }

    /**
     * What a non-admin may see: their own task, or one still in the marketplace pool while the marketplace is open. Agency invites
     * (V109): someone in the folder through an assignment has no pool: their own tasks are all there is. {@code marketplaceOpen} is
     * asked last, so a read of one's own task costs no query.
     */
    public static boolean isVisibleToMember(Task task, String callerUserId, WorkspaceMember member, BooleanSupplier marketplaceOpen) {
        if (callerUserId != null && callerUserId.equals(task.getAssigneeId())) {
            return true;
        }
        return !member.seesOnlyAssignedTasks()
                && task.getAssigneeId() == null && TaskStatusCatalog.WAITING_FOR_ASSIGN.equals(task.getStatus())
                && marketplaceOpen.getAsBoolean();
    }

    /** Closed unless the folder says otherwise. */
    public static boolean isMarketplaceOpen(WorkspaceMemberRepository workspaceMemberRepository, String workspaceId) {
        return Boolean.TRUE.equals(workspaceMemberRepository.findMarketplaceOpen(workspaceId));
    }

    // Workspace phải còn ACTIVE mới cho ghi — verifyAccess/WorkspaceMember không bao giờ load Workspace
    // nên workspace trong thùng rác vẫn pass (đúng lỗ hổng F02-2/F03 B2 đã vá ở chỗ khác).
    public Workspace loadActiveWorkspace(String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        return workspace;
    }

    public static boolean isAdmin(WorkspaceRole role) {
        return role == WorkspaceRole.OWNER || role == WorkspaceRole.ADMIN;
    }
}
