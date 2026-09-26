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
import xyz.hustlytasker.tenant.dto.response.WorkspaceMemberResponse;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceService;

import java.util.List;
import java.util.Map;

/**
 * BG7 D2 (D-BG7-15) — status là chữ tiếng Việt tự do ({@link TaskStatusCatalog#VALID}); AI cần danh sách đúng từng ký tự + những
 * status NGƯỜI GỌI được đặt, theo đúng luật {@code TaskTransitionGuard.ensureCallerAllowed} + {@code updateTaskStatus}. Hai chính
 * tả di sản ({@code ASSIGNED_LEGACY}, {@code CANCELLED_LEGACY}) không liệt kê: không đường ghi nào sinh ra chúng.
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
            "A non-admin member can only change the status of a task assigned to them, cannot set a terminal or client-facing "
                    + "status, and cannot change a task that is already in a terminal status.",
            "'" + TaskStatusCatalog.WAITING_FOR_ASSIGN + "' and '" + TaskStatusCatalog.ASSIGNED + "' follow the assignee: "
                    + "setting either one gives '" + TaskStatusCatalog.ASSIGNED + "' when the task has an assignee, otherwise '"
                    + TaskStatusCatalog.WAITING_FOR_ASSIGN + "'.",
            "Moving from '" + TaskStatusCatalog.IN_PROGRESS + "' to '" + TaskStatusCatalog.REVISION + "' needs a product link.",
            "'" + TaskStatusCatalog.CANCELLED + "' cancels and archives the task.");

    private final McpScope scope;
    private final WorkspaceService workspaceService;

    @Override
    public String name() {
        return "list_task_statuses";
    }

    @Override
    public String description() {
        return "Lists every task status of HustlyTasker (exact Vietnamese text), whether it is terminal or visible to the "
                + "client, and which ones YOU may set in this workspace given your role, plus the rules for changing a status.";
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
        List<Status> statuses = ORDERED.stream().map(status -> {
            boolean terminal = TaskStatusCatalog.TERMINAL.contains(status);
            boolean clientFacing = TaskStatusCatalog.CLIENT_FACING.contains(status);
            return new Status(status, terminal, clientFacing, TaskStatusCatalog.ASSIGNMENT_COUPLED.contains(status),
                    isAdmin || (!terminal && !clientFacing));
        }).toList();
        return new Result(myRole, statuses, RULES);
    }

    public record Status(String status, boolean terminal, boolean clientFacing, boolean followsAssignee, boolean youCanSet) {
    }

    public record Result(WorkspaceRole yourRole, List<Status> statuses, List<String> rules) {
    }
}
