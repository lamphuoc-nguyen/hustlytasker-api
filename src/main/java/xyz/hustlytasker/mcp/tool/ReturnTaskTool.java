package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.task.service.TaskMarketplaceService;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.util.Map;

/** BG7 E — trả task vừa nhận về phiên chợ (người nhận, trong cửa sổ ngắn sau khi nhận — luật trong service). */
@Component
@RequiredArgsConstructor
public class ReturnTaskTool implements McpTool {

    private final McpScope scope;
    private final TaskMarketplaceService taskMarketplaceService;

    @Override
    public String name() {
        return "return_task";
    }

    @Override
    public String description() {
        return "Gives back a task you claimed from the marketplace, within 10 minutes of claiming and while it is still '"
                + TaskStatusCatalog.ASSIGNED + "', so others can claim it. Tasks an admin assigned cannot be returned. Needs "
                + "the task's current version. " + McpArgs.RETURNS_TASK;
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(
                "taskId", McpArgs.id("Task id."),
                "version", McpArgs.version()), "taskId", "version");
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public Object call(McpCallContext context) {
        Map<String, Object> args = context.arguments();
        String taskId = scope.requireTask(context.caller(), McpArgs.string(args, "taskId"));
        return taskMarketplaceService.returnTask(context.caller().userId(), taskId, McpArgs.requiredInteger(args, "version"));
    }
}
