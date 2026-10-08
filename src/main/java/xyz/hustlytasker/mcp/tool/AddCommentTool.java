package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.portal.service.TaskCommentActionsService;

import java.util.Map;

/**
 * BG7 E (Q-BG7-2 (4), D-BG7-11 (5)) — bình luận NỘI BỘ. Không có tham số phạm vi: {@code createInternal} cố định INTERNAL trong
 * service, để chữ khách viết không dụ được AI nhắn ra cổng khách dưới tên nhân viên. {@code parentId} phải thuộc chính task.
 */
@Component
@RequiredArgsConstructor
public class AddCommentTool implements McpTool {

    private final McpScope scope;
    private final TaskCommentActionsService taskCommentActionsService;

    @Override
    public String name() {
        return "add_comment";
    }

    @Override
    public String description() {
        return "Adds an INTERNAL comment to a task, visible to staff only, never to the client. Optionally reply to a comment "
                + "of the same task with parentId (see get_task_activity). Write @username (see list_members) to notify a colleague.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(
                "taskId", McpArgs.id("Task id."),
                "body", McpArgs.str("Comment text.", 1, 10_000),
                "parentId", McpArgs.id("Comment id to reply to.")), "taskId", "body");
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public Object call(McpCallContext context) {
        Map<String, Object> args = context.arguments();
        String taskId = scope.requireTask(context.caller(), McpArgs.string(args, "taskId"));
        return taskCommentActionsService.createInternal(context.caller().userId(), taskId, McpArgs.string(args, "body"),
                McpArgs.string(args, "parentId"));
    }
}
