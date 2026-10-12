package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskTransitionGuard;
import xyz.hustlytasker.tenant.dto.response.WorkspaceMemberResponse;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.AutomationSwitches;
import xyz.hustlytasker.tenant.service.WorkspaceService;

import java.util.List;
import java.util.Map;

/**
 * BG7 D2 (D-BG7-15) — status là chữ tiếng Việt tự do ({@link TaskStatusCatalog#VALID}); AI cần danh sách đúng từng ký tự + những
 * status NGƯỜI GỌI được đặt, theo đúng luật {@code TaskTransitionGuard.ensureManualMoveAllowed} + {@code updateTaskStatus}. Hai chính
 * tả di sản ({@code ASSIGNED_LEGACY}, {@code CANCELLED_LEGACY}) không liệt kê: không đường ghi nào sinh ra chúng.
 *
 * <p>Spec v2 W4: an editor is never shown a target the guard refuses outright (closed, client group, A3, A4), nor any target
 * while the workspace locks editors' status changes (T4). Targets that depend on where the task is now say so in
 * {@code onlyWhen}; the service still decides every call.
 */
@Component
@RequiredArgsConstructor
public class ListTaskStatusesTool implements McpTool {

    /** Thứ tự hiển thị: 7 status lõi rồi 6 status review. Phải bằng {@code VALID} trừ hai chính tả di sản (test ghim). */
    public static final List<String> ORDERED = List.of(
            TaskStatusCatalog.WAITING_FOR_ASSIGN,
            TaskStatusCatalog.ASSIGNED,
            TaskStatusCatalog.IN_PROGRESS,
            TaskStatusCatalog.REVISION,
            TaskStatusCatalog.OVERDUE,
            TaskStatusCatalog.COMPLETED,
            TaskStatusCatalog.CANCELLED,
            TaskStatusCatalog.REVIEW_A2,
            TaskStatusCatalog.REVIEW_A3,
            TaskStatusCatalog.REVIEW_A4,
            TaskStatusCatalog.REVIEW_A5,
            TaskStatusCatalog.REVIEW_A6,
            TaskStatusCatalog.REVIEW_A7);

    static final List<String> RULES = List.of(
            "Statuses are Vietnamese text and must be sent exactly as listed.",
            "A non-admin member (editor) can only change the status of a task assigned to them, and only between the "
                    + "production statuses ('" + TaskStatusCatalog.ASSIGNED + "', '" + TaskStatusCatalog.IN_PROGRESS + "', '"
                    + TaskStatusCatalog.OVERDUE + "') and the internal-review statuses ('" + TaskStatusCatalog.REVISION + "', '"
                    + TaskStatusCatalog.REVIEW_A2 + "'). Closing a task, putting it in front of the client ('"
                    + TaskStatusCatalog.REVIEW_A5 + "', '" + TaskStatusCatalog.REVIEW_A6 + "', '" + TaskStatusCatalog.REVIEW_A7
                    + "') and closing a feedback round ('" + TaskStatusCatalog.REVIEW_A3 + "') are for admins, and so is moving a "
                    + "task that is closed or with the client.",
            "An editor cannot move a task out of '" + TaskStatusCatalog.OVERDUE + "' (the manager decides), cannot put a task "
                    + "that is still '" + TaskStatusCatalog.ASSIGNED + "' into review (start it first: '"
                    + TaskStatusCatalog.IN_PROGRESS + "'), and cannot set '" + TaskStatusCatalog.REVIEW_A4 + "' at all (that is "
                    + "'Confirm fix done' in the app, from '" + TaskStatusCatalog.REVIEW_A3 + "').",
            "A workspace may lock status changes for editors: then an editor changes no status here; the app's Start, Submit "
                    + "and Confirm fix done buttons still work.",
            "An admin cannot reopen a closed task ('" + TaskStatusCatalog.COMPLETED + "', '" + TaskStatusCatalog.CANCELLED
                    + "') through MCP or in bulk (only cancel it). Setting '" + TaskStatusCatalog.REVIEW_A5 + "' SENDS the "
                    + "task to the client, like 'Approve & send' in the app: its finished cuts go on the client link and the "
                    + "client's followers are emailed (refused when no cut has finished processing). '"
                    + TaskStatusCatalog.REVIEW_A6 + "' and '" + TaskStatusCatalog.REVIEW_A7 + "' only on a task whose client "
                    + "link is already live.",
            "'" + TaskStatusCatalog.WAITING_FOR_ASSIGN + "' and '" + TaskStatusCatalog.ASSIGNED + "' follow the assignee: "
                    + "setting either one gives '" + TaskStatusCatalog.ASSIGNED + "' when the task has an assignee, otherwise '"
                    + TaskStatusCatalog.WAITING_FOR_ASSIGN + "'. Except for an admin: '" + TaskStatusCatalog.WAITING_FOR_ASSIGN
                    + "' returns the task to the queue, like unassign_task — its assignee and deadline are removed (refused "
                    + "on a closed task).",
            "A member moving from '" + TaskStatusCatalog.IN_PROGRESS + "' to '" + TaskStatusCatalog.REVISION
                    + "' needs a product link.",
            "'" + TaskStatusCatalog.CANCELLED + "' cancels and archives the task.");

    static final String ONLY_WITH_LIVE_CLIENT_LINK = "Only on a task whose client link is already live; otherwise send it "
            + "first (set '" + TaskStatusCatalog.REVIEW_A5 + "', or 'Approve & send' in the app).";
    /** W3-A: an admin's A5 is the send itself (§9.4). */
    static final String SENDS_TO_CLIENT = "Sends the task to the client like 'Approve & send': its finished cuts go on the "
            + "client link. Refused when no cut has finished processing.";
    static final String ONLY_AFTER_START = "Not from '" + TaskStatusCatalog.ASSIGNED + "': start the task first ('"
            + TaskStatusCatalog.IN_PROGRESS + "').";
    static final String OVERDUE_IS_FINAL = "Takes the task out of pending pay; only a manager can move it out again.";

    private final McpScope scope;
    private final WorkspaceService workspaceService;
    private final AutomationSwitches automationSwitches;

    @Override
    public String name() {
        return "list_task_statuses";
    }

    @Override
    public String description() {
        return "Lists every task status of HustlyTasker (exact Vietnamese text), whether it is terminal or visible to the "
                + "client, and which ones YOU may set in this workspace given your role and the workspace's lock on editors' "
                + "status changes (with the condition, if any), plus the rules for changing a status.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props("workspaceId", McpArgs.id("Workspace id from list_my_workspaces.")), "workspaceId");
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    @Override
    public Object call(McpCallContext context) {
        String userId = context.caller().userId();
        String workspaceId = scope.requireWorkspace(context.caller(), McpArgs.string(context.arguments(), "workspaceId"));
        // getMembers kiểm MEMBER+ (và khoá LOCKED); vai trò của người gọi đọc từ chính danh sách đó.
        WorkspaceRole myRole = workspaceService.getMembers(userId, workspaceId).stream()
                .filter(member -> userId.equals(member.getUserId()))
                .map(WorkspaceMemberResponse::getRole)
                .findFirst()
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        boolean isAdmin = myRole == WorkspaceRole.OWNER || myRole == WorkspaceRole.ADMIN;
        // T4 binds editors only; an admin never reads it.
        boolean lockedForMe = !isAdmin && automationSwitches.t4(workspaceId);
        List<Status> statuses = ORDERED.stream().map(status -> {
            boolean terminal = TaskStatusCatalog.TERMINAL.contains(status);
            boolean clientFacing = TaskStatusCatalog.CLIENT_FACING.contains(status);
            boolean canSet = isAdmin || (!lockedForMe && TaskTransitionGuard.editorMayTarget(status));
            return new Status(status, terminal, clientFacing, TaskStatusCatalog.ASSIGNMENT_COUPLED.contains(status),
                    canSet, canSet ? onlyWhen(status, isAdmin) : null);
        }).toList();
        return new Result(myRole, lockedForMe, statuses, RULES);
    }

    /** The from-dependent part of the guard, in words, for a target the caller may set at all. */
    private static String onlyWhen(String status, boolean isAdmin) {
        if (isAdmin) {
            if (TaskStatusCatalog.REVIEW_A5.equals(status)) {
                return SENDS_TO_CLIENT;
            }
            return TaskStatusCatalog.CLIENT_REVIEW_GROUP.contains(status) ? ONLY_WITH_LIVE_CLIENT_LINK : null;
        }
        if (TaskStatusCatalog.OVERDUE.equals(status)) {
            return OVERDUE_IS_FINAL;
        }
        return TaskStatusCatalog.INTERNAL_REVIEW_GROUP.contains(status) ? ONLY_AFTER_START : null;
    }

    /**
     * @param onlyWhen null when the status can be set from wherever the task is now (for this caller); otherwise the
     *                 condition, in words
     */
    public record Status(String status, boolean terminal, boolean clientFacing, boolean followsAssignee, boolean youCanSet,
                         String onlyWhen) {
    }

    /** @param statusLockedForYou the workspace locks editors' status changes (T4) and you are an editor */
    public record Result(WorkspaceRole yourRole, boolean statusLockedForYou, List<Status> statuses, List<String> rules) {
    }
}
