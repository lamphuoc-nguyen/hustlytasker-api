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
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.util.Map;

/** BG7 E — giao task cho một thành viên (ADMIN, CAS; lịch rảnh/bận do service kiểm). */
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
        return "Assigns or reassigns a task to a workspace member, or to anyone else in the agency, who joins this workspace as an Editor "
                + "(workspace admins only; user ids from list_members). The "
                + "status is always reset to '" + TaskStatusCatalog.ASSIGNED + "', even if work had started. Refused on a '"
                + TaskStatusCatalog.COMPLETED + "' or cancelled task, or for a member unavailable on the deadline. "
                + "Needs the task's current version. " + McpArgs.RETURNS_TASK;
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
