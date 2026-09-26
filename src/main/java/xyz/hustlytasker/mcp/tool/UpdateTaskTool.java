package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.mcp.server.McpValidation;
import xyz.hustlytasker.task.dto.request.UpdateTaskRequest;
import xyz.hustlytasker.task.service.TaskService;

import java.util.Map;

/** BG7 E — sửa chi tiết task (ADMIN; CAS theo {@code version}; khoá kỳ lương khi đổi trường tiền — luật trong service). */
@Component
@RequiredArgsConstructor
public class UpdateTaskTool implements McpTool {

    private final McpScope scope;
    private final McpValidation validation;
    private final TaskService taskService;

    @Override
    public String name() {
        return "update_task";
    }

    @Override
    public String description() {
        return "Changes a task's details (workspace admins only). Only the fields you pass change. Needs the task's current "
                + "version. Money fields cannot change once the month's payroll is locked or the assignee was paid. Use "
                + "update_task_status, assign_task and unassign_task for status and assignee.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(McpArgs.concat(TaskWriteFields.single(),
                "taskId", McpArgs.id("Task id."),
                "version", McpArgs.version())), "taskId", "version");
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public Object call(McpCallContext context) {
        Map<String, Object> args = context.arguments();
        String taskId = scope.requireTask(context.caller(), McpArgs.string(args, "taskId"));
        UpdateTaskRequest request = validation.valid(UpdateTaskRequest.builder()
                .title(McpArgs.string(args, "title"))
                .deadline(McpArgs.dateTime(args, "deadline"))
                .type(McpArgs.string(args, "type"))
                .value(McpArgs.decimal(args, "value"))
                .jobPriceUSD(McpArgs.decimal(args, "jobPriceUSD"))
                .wageVND(McpArgs.decimal(args, "wageVND"))
                .exchangeRate(McpArgs.decimal(args, "exchangeRate"))
                .notesVi(McpArgs.string(args, "notesVi"))
                .notesEn(McpArgs.string(args, "notesEn"))
                .fileLink(McpArgs.string(args, "fileLink"))
                .collectFilesLink(McpArgs.string(args, "collectFilesLink"))
                .references(McpArgs.string(args, "references"))
                .resources(McpArgs.string(args, "resources"))
                .version(McpArgs.requiredInteger(args, "version"))
                .build());
        return taskService.updateTask(context.caller().userId(), taskId, request);
    }
}
