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
import xyz.hustlytasker.tenant.service.WorkspaceService;

import java.util.Map;

/** BG7 E (Q-BG7-2 (2)) — mở / đóng phiên chợ của workspace (ADMIN + trần bật/tắt theo workspace — luật trong service). */
@Component
@RequiredArgsConstructor
public class SetMarketplaceOpenTool implements McpTool {

    private final McpScope scope;
    private final WorkspaceService workspaceService;

    @Override
    public String name() {
        return "set_marketplace_open";
    }

    @Override
    public String description() {
        return "Opens or closes a workspace's task marketplace (workspace admins only; opening needs the MARKETPLACE_PUBLISH "
                + "plan feature, and toggling is rate-limited). While open, members not ranked D can claim its unassigned '"
                + TaskStatusCatalog.WAITING_FOR_ASSIGN + "' tasks.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(
                "workspaceId", McpArgs.id("Workspace id from list_my_workspaces."),
                "open", McpArgs.bool("true to open, false to close.")), "workspaceId", "open");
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
        Boolean open = McpArgs.bool(args, "open");
        if (open == null) {
            throw new AppException(ErrorCode.BAD_REQUEST, "thiếu open");
        }
        return workspaceService.toggleMarketplace(context.caller().userId(), workspaceId, open);
    }
}
