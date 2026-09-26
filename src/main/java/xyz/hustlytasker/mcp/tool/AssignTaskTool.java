package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.mcp.server.McpValidation;
import xyz.hustlytasker.task.dto.request.AssignTaskRequest;
import xyz.hustlytasker.task.service.TaskService;

import java.util.Map;

/** BG7 E — giao task cho một thành viên (ADMIN, CAS; lịch rảnh/bận + hạng do service kiểm). */
@Component
@RequiredArgsConstructor
public class AssignTaskTool implements McpTool {

    private final McpScope scope;
    private final McpValidation validation;
    private final TaskService taskService;

    @Override
    public String name() {
        return "assign_task";
    }

    @Override
    public String description() {
        return "Assigns a task to a workspace member (workspace admins only); the status follows the assignee. Needs the "
                + "task's current version. Use list_members for user ids.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(
                "taskId", McpArgs.id("Task id."),
                "assigneeId", McpArgs.id("User id of the new assignee."),
                "version", McpArgs.version()), "taskId", "assigneeId", "version");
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
        AssignTaskRequest request = validation.valid(AssignTaskRequest.builder()
                .assigneeId(McpArgs.string(args, "assigneeId"))
                .version(McpArgs.requiredInteger(args, "version"))
                .build());
        return taskService.assignTask(context.caller().userId(), taskId, request);
    }
}
