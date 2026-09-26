package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.analytics.service.LeaderboardService;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;

import java.util.Map;

/** BG7 D2 — bảng vàng top 10 của workspace; mọi thành viên xem được, như app (gate ANALYTICS trong service). */
@Component
@RequiredArgsConstructor
public class GetLeaderboardTool implements McpTool {

    private final McpScope scope;
    private final LeaderboardService leaderboardService;

    @Override
    public String name() {
        return "get_leaderboard";
    }

    @Override
    public String description() {
        return "Returns the workspace leaderboard: the top 10 members by revenue, then completed task count, the same board "
                + "every member sees in the app. Needs the ANALYTICS feature of the plan.";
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
        String workspaceId = scope.requireWorkspace(context.caller(), McpArgs.string(context.arguments(), "workspaceId"));
        return Map.of("items", leaderboardService.getLeaderboard(context.caller().userId(), workspaceId));
    }
}
