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

import java.util.Map;

/**
 * BG7 E — đổi trạng thái (D-BG7-15): danh sách status trong mô tả + enum của schema sinh từ {@link ListTaskStatusesTool#ORDERED}
 * lúc khởi động. Luật MEMBER/ADMIN, terminal, khách thấy, productLink, huỷ = lưu trữ đều nằm trong {@code updateTaskStatus};
 * spec v2 W4: the call runs as the AI (TaskStatusOrigin, set by the invoker), so the guard treats it as an AI move — a
 * closed task is never reopened from here (R1: explicit admin action only).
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

    /**
     * Spec v2 §10 / R1 / R6 / T4 (W4): the same rules {@code TaskTransitionGuard.ensureManualMoveAllowed} enforces — the
     * text only tells the AI what to expect; the service refuses anything else whatever the description says.
     */
    @Override
    public String description() {
        // ≤ 450 characters (McpWriteToolsIntegrationTest): the detail lives in list_task_statuses' rules.
        return "Moves a task to another status (exact enum values). list_task_statuses says which ones you may set and when. "
                + "An editor moves only their own task, within production and internal review, and not while the workspace locks "
                + "editors. An admin's move to client review sends the task's finished cuts to the client. Closed tasks "
                + "are not reopened here. Needs the current version. " + McpArgs.RETURNS_TASK;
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
