package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.task.service.TaskService;

import java.util.Map;

/** BG7 E — thu hồi task về "chưa giao" (ADMIN, CAS). */
@Component
@RequiredArgsConstructor
public class UnassignTaskTool implements McpTool {

    private final McpScope scope;
    private final TaskService taskService;

    @Override
    public String name() {
        return "unassign_task";
    }

    @Override
    public String description() {
        return "Removes the assignee from a task so it waits for assignment again (workspace admins only). Needs the task's "
                + "current version.";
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
    public boolean destructive() {
        return true;
    }

    @Override
    public Object call(McpCallContext context) {
        Map<String, Object> args = context.arguments();
        String taskId = scope.requireTask(context.caller(), McpArgs.string(args, "taskId"));
        return taskService.unassignTask(context.caller().userId(), taskId, McpArgs.requiredInteger(args, "version"));
    }
}
