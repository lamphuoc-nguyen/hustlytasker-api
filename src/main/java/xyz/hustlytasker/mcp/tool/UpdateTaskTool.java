package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.task.util.TaskNotesHtml;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.mcp.server.McpValidation;
import xyz.hustlytasker.task.dto.request.UpdateTaskRequest;
import xyz.hustlytasker.task.service.TaskService;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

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
        return "Changes a task's details (workspace admins only). Only the fields you pass change; a field cannot be cleared "
                + "(an empty value keeps the old one). A deadline is ignored while the task is '" + TaskStatusCatalog.COMPLETED
                + "'. Money and the payroll period cannot change once the task's payroll period is locked or the "
                + "assignee was paid. Needs the current version. Status and assignee have their own tools. "
                + McpArgs.RETURNS_TASK;
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(McpArgs.concat(TaskWriteFields.delivery(TaskWriteFields.single()),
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
                .deadline(McpArgs.string(args, "deadline"))
                .deadlineDate(McpArgs.string(args, "deadlineDate"))
                .deadlineAllDay(McpArgs.bool(args, "deadlineAllDay"))
                .deadlineTimeZone(McpArgs.string(args, "deadlineTimeZone"))
                .type(McpArgs.string(args, "type"))
                .value(McpArgs.decimal(args, "value"))
                .jobPriceUSD(McpArgs.decimal(args, "jobPriceUSD"))
                .wageVND(McpArgs.decimal(args, "wageVND"))
                .exchangeRate(McpArgs.decimal(args, "exchangeRate"))
                .notesVi(TaskNotesHtml.fromPlainOrHtml(McpArgs.string(args, "notesVi")))
                .notesEn(TaskNotesHtml.fromPlainOrHtml(McpArgs.string(args, "notesEn")))
                .fileLink(McpArgs.string(args, "fileLink"))
                .collectFilesLink(McpArgs.string(args, "collectFilesLink"))
                .references(McpArgs.string(args, "references"))
                .resources(McpArgs.string(args, "resources"))
                .payrollPeriodId(McpArgs.string(args, "payrollPeriodId"))
                .version(McpArgs.requiredInteger(args, "version"))
                .build());
        return taskService.updateTask(context.caller().userId(), taskId, request);
    }
}
