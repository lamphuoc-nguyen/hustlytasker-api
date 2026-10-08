package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.task.service.TaskService;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.util.Map;

/** BG7 E — khôi phục task đã huỷ (ADMIN, CAS; trạng thái đích do service suy từ người nhận). Thay "xoá cứng" của hệ cũ. */
@Component
@RequiredArgsConstructor
public class RestoreTaskTool implements McpTool {

    private final McpScope scope;
    private final TaskService taskService;

    @Override
    public String name() {
        return "restore_task";
    }

    @Override
    public String description() {
        return "Restores a cancelled task (workspace admins only); it goes back to waiting or assigned depending on its "
                + "assignee. Cancelled tasks are archived, so list_tasks and search_tasks do not show them. Needs the task's "
                + "current version. " + McpArgs.RETURNS_TASK;
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(
                "taskId", McpArgs.id("Task id of a cancelled task."),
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
        return taskService.restoreCancelledTask(context.caller().userId(), taskId, McpArgs.requiredInteger(args, "version"));
    }
}
