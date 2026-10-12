package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.mcp.server.McpValidation;
import xyz.hustlytasker.task.dto.request.BulkTaskAssignRequest;
import xyz.hustlytasker.task.service.TaskBulkService;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.util.Map;

/** BG7 E — giao / thu hồi hàng loạt (ADMIN, ≤ 50; không truyền assigneeId ⇒ thu hồi — đúng luật TaskBulkService.assign). */
@Component
@RequiredArgsConstructor
public class BulkAssignTool implements McpTool {

    private final McpScope scope;
    private final McpValidation validation;
    private final TaskBulkService taskBulkService;

    @Override
    public String name() {
        return "bulk_assign";
    }

    @Override
    public String description() {
        return BulkItems.description("Assigns tasks to one member, or removes their assignee when assigneeId is omitted,")
                + " Assigning sets '" + TaskStatusCatalog.ASSIGNED + "' and unassigning '" + TaskStatusCatalog.WAITING_FOR_ASSIGN
                + "' (also clears the deadline); a '" + TaskStatusCatalog.COMPLETED + "' or cancelled task is refused.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(
                "workspaceId", McpArgs.id("Workspace id from list_my_workspaces."),
                "items", BulkItems.schema(),
                "assigneeId", McpArgs.id("User id of the new assignee; omit to unassign.")), "workspaceId", "items");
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
        BulkTaskAssignRequest request = validation.valid(BulkTaskAssignRequest.builder()
                .items(BulkItems.parse(args))
                .assigneeId(McpArgs.string(args, "assigneeId"))
                .build());
        return taskBulkService.assign(context.caller().userId(), workspaceId, request);
    }
}
