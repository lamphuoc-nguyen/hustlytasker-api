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
 * BG7 D2 — số task hoàn tất của một người trong workspace. Không truyền {@code userId} ⇒ chính mình. Luật "ADMIN của workspace
 * HOẶC chính người đó" + gate {@code ANALYTICS} nằm trong {@code AnalyticsService} (E2, P4-18).
 *
 * <p>Round A2 (owner Q3, 2026-10-12): điểm phạt / sổ ghi lỗi đã gỡ khỏi hệ thống — kết quả không còn {@code errors} (theo mã lỗi)
 * và {@code performance} không còn {@code totalPenalty}.
 *
 * <p>Round B (plan §4.6, 2026-10-13): theo kỳ lương ({@code periodId} tuỳ chọn, cùng luật mặc định với app);
 * {@code performance} nêu kỳ đã đếm.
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
        return "Returns one person's count of tasks in "
                + GetLeaderboardTool.quoted(TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES) + " in a workspace. "
                + GetLeaderboardTool.PERIOD_RULE + " Without userId it returns your own; only a workspace admin may ask about "
                + "someone else. Needs the ANALYTICS feature of the plan.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(
                "workspaceId", McpArgs.id("Workspace id from list_my_workspaces."),
                "userId", McpArgs.id("Whose performance (admins only; default: you)."),
                "periodId", GetLeaderboardTool.periodIdSchema()), "workspaceId");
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
        // Round B: `performance` = the app's UserPerformanceResponse — `taskCount` plus the period it counted
        // (`periodId`, `periodName`, `periodStatus`, `periodDefaulted`).
        result.put("performance", analyticsService.getUserPerformanceScore(caller, workspaceId, target,
                McpArgs.string(context.arguments(), "periodId")));
        return result;
    }
}
