package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.analytics.service.AnalyticsService;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * BG7 D2 — điểm hiệu suất + lỗi của một người trong workspace. Không truyền {@code userId} ⇒ chính mình. Luật "ADMIN của workspace
 * HOẶC chính người đó" + gate {@code ANALYTICS} nằm trong {@code AnalyticsService} (E2, P4-18).
 */
@Component
@RequiredArgsConstructor
public class GetMyPerformanceTool implements McpTool {

    private final McpScope scope;
    private final AnalyticsService analyticsService;

    @Override
    public String name() {
        return "get_my_performance";
    }

    @Override
    public String description() {
        // R10: "completed" is Hoàn tất only — Revision is no longer counted (built from the catalog, like the leaderboard).
        return "Returns one person's numbers in a workspace: count of tasks in "
                + GetLeaderboardTool.quoted(TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES) + ", total penalty points, "
                + "plus their recorded errors grouped by error code. Without userId it returns your own; only a workspace admin "
                + "may ask about someone else. Needs the ANALYTICS feature of the plan.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(
                "workspaceId", McpArgs.id("Workspace id from list_my_workspaces."),
                "userId", McpArgs.id("Whose performance (admins only; default: you).")), "workspaceId");
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    @Override
    public Object call(McpCallContext context) {
        String caller = context.caller().userId();
        String workspaceId = scope.requireWorkspace(context.caller(), McpArgs.string(context.arguments(), "workspaceId"));
        String target = McpArgs.string(context.arguments(), "userId");
        if (target == null) {
            target = caller;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userId", target);
        result.put("performance", analyticsService.getUserPerformanceScore(caller, workspaceId, target));
        result.put("errors", analyticsService.getUserErrorDetails(caller, workspaceId, target));
        return result;
    }
}
