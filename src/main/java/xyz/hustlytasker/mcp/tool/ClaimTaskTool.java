package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.task.service.TaskMarketplaceService;

import java.util.Map;

/**
 * BG7 E — nhận task từ phiên chợ CHO CHÍNH MÌNH (D-BG7-11 (3)): không có tham số người nhận; hệ cũ nhận hộ được bất kỳ
 * {@code userId}. Hạng, marketplace mở, trần nhận… do {@code TaskMarketplaceService.claimTask} kiểm.
 */
@Component
@RequiredArgsConstructor
public class ClaimTaskTool implements McpTool {

    private final McpScope scope;
    private final TaskMarketplaceService taskMarketplaceService;

    @Override
    public String name() {
        return "claim_task";
    }

    @Override
    public String description() {
        return "Claims an open marketplace task for yourself (never for someone else). Needs the task's current version from "
                + "list_marketplace_tasks. Fails if the marketplace is closed, the task was taken, or your rank does not allow "
                + "claiming. " + McpArgs.RETURNS_TASK;
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(
                "taskId", McpArgs.id("Task id from list_marketplace_tasks."),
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
        return taskMarketplaceService.claimTask(context.caller().userId(), taskId, McpArgs.requiredInteger(args, "version"));
    }
}
