package xyz.hustlytasker.mcp.tool;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.task.dto.request.BulkTaskItem;

import java.util.List;
import java.util.Map;

/**
 * {@code items} của ba tool bulk. Trần {@value #LIMIT} (D-BG7-11 (4); app cho {@code BulkTaskItem.MAX_ITEMS} = 200) kiểm trong
 * Java chứ không bằng {@code maxItems} của schema, để lượt vượt trần về đúng mã {@code MCP_BULK_LIMIT_EXCEEDED} cho AI đọc được.
 * Task nằm ngoài workspace (kể cả profile khác) ⇒ dòng đó lỗi {@code TASK_NOT_FOUND} trong service.
 */
final class BulkItems {

    static final int LIMIT = 50;

    private BulkItems() {
    }

    static Map<String, Object> schema() {
        return Map.of("type", "array", "minItems", 1,
                "description", "Tasks to change, at most " + LIMIT + " per call, each with its current version.",
                "items", McpArgs.object(McpArgs.props(
                        "taskId", McpArgs.id("Task id."),
                        "version", McpArgs.version()), "taskId", "version"));
    }

    static List<BulkTaskItem> parse(Map<String, Object> args) {
        List<Map<String, Object>> raw = McpArgs.objects(args, "items");
        if (raw.size() > LIMIT) {
            throw new AppException(ErrorCode.MCP_BULK_LIMIT_EXCEEDED);
        }
        return raw.stream().map(item -> BulkTaskItem.builder()
                .taskId(McpArgs.string(item, "taskId"))
                .version(McpArgs.integer(item, "version"))
                .build()).toList();
    }

    static String description(String action) {
        return action + " for up to " + LIMIT + " tasks of one workspace in one call (workspace admins only). Each task needs "
                + "its current version. The result has one row per task: a row can fail (for example a stale version) while "
                + "the others succeed. List each taskId once.";
    }
}
