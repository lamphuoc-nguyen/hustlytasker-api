package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.mcp.server.McpValidation;
import xyz.hustlytasker.task.dto.request.BulkTaskStatusRequest;
import xyz.hustlytasker.task.service.TaskBulkService;

import java.util.Map;

/** BG7 E — đổi trạng thái hàng loạt (ADMIN, ≤ 50, kết quả theo từng dòng — TaskBulkService). */
@Component
@RequiredArgsConstructor
public class BulkUpdateStatusTool implements McpTool {

    private final McpScope scope;
    private final McpValidation validation;
    private final TaskBulkService taskBulkService;

    @Override
    public String name() {
        return "bulk_update_status";
    }

    @Override
    public String description() {
        // Spec v2 W4: each row runs the single-task rules (TaskTransitionGuard) — the two an admin meets are named here.
        return BulkItems.description("Moves tasks to one status") + " Statuses: see list_task_statuses. Closed tasks are not "
                + "reopened in bulk. Client review sends each task's finished cuts (none: the row fails); later client "
                + "statuses need a live link.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(
                "workspaceId", McpArgs.id("Workspace id from list_my_workspaces."),
                "items", BulkItems.schema(),
                "status", McpArgs.enumOf("New status, exactly as listed.", ListTaskStatusesTool.ORDERED),
                "notes", McpArgs.str("Optional note for this change.", 0, 5_000)), "workspaceId", "items", "status");
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public boolean destructive() {
        return true;
    }

    @Override
    public Object call(McpCallContext context) {
        Map<String, Object> args = context.arguments();
        String workspaceId = scope.requireWorkspace(context.caller(), McpArgs.string(args, "workspaceId"));
        BulkTaskStatusRequest request = validation.valid(BulkTaskStatusRequest.builder()
                .items(BulkItems.parse(args))
                .status(McpArgs.string(args, "status"))
                .notes(McpArgs.string(args, "notes"))
                .build());
        return taskBulkService.updateStatus(context.caller().userId(), workspaceId, request);
    }
}
