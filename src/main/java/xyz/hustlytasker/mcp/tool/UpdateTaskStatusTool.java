package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.mcp.server.McpValidation;
import xyz.hustlytasker.task.dto.request.UpdateTaskStatusRequest;
import xyz.hustlytasker.task.service.TaskService;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.util.Map;

/**
 * BG7 E — đổi trạng thái (D-BG7-15): danh sách status trong mô tả + enum của schema sinh từ {@link ListTaskStatusesTool#ORDERED}
 * lúc khởi động. Luật MEMBER/ADMIN, terminal, khách thấy, productLink, huỷ = lưu trữ đều nằm trong {@code updateTaskStatus}.
 */
@Component
@RequiredArgsConstructor
public class UpdateTaskStatusTool implements McpTool {

    private final McpScope scope;
    private final McpValidation validation;
    private final TaskService taskService;

    @Override
    public String name() {
        return "update_task_status";
    }

    @Override
    public String description() {
        return "Moves a task to another status (exact values in the enum; list_task_statuses shows which you may set). A "
                + "member may only move their own tasks, cannot set '" + TaskStatusCatalog.COMPLETED + "', '"
                + TaskStatusCatalog.CANCELLED + "' or '" + TaskStatusCatalog.REVIEW_A5 + "', and cannot move a task out of '"
                + TaskStatusCatalog.COMPLETED + "' or '" + TaskStatusCatalog.CANCELLED + "'. '" + TaskStatusCatalog.CANCELLED
                + "' archives. '" + TaskStatusCatalog.IN_PROGRESS + "' to '" + TaskStatusCatalog.REVISION + "' needs "
                + "productLink. Needs the current version. " + McpArgs.RETURNS_TASK;
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(
                "taskId", McpArgs.id("Task id."),
                "status", McpArgs.enumOf("New status, exactly as listed.", ListTaskStatusesTool.ORDERED),
                "version", McpArgs.version(),
                "notes", McpArgs.str("Optional note for this change.", 0, 5_000),
                "productLink", McpArgs.str("Link to the delivered work (required when submitting for revision).", 1, 2_000)),
                "taskId", "status", "version");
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
        UpdateTaskStatusRequest request = validation.valid(UpdateTaskStatusRequest.builder()
                .status(McpArgs.string(args, "status"))
                .version(McpArgs.requiredInteger(args, "version"))
                .notes(McpArgs.string(args, "notes"))
                .productLink(McpArgs.string(args, "productLink"))
                .build());
        return taskService.updateTaskStatus(context.caller().userId(), taskId, request);
    }
}
