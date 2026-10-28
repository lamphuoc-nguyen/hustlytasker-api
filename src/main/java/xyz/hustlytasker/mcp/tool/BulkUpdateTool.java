package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.task.util.TaskNotesHtml;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.mcp.server.McpValidation;
import xyz.hustlytasker.task.dto.request.BulkTaskUpdateRequest;
import xyz.hustlytasker.task.service.TaskBulkService;

import java.util.Map;

/** BG7 E — sửa chi tiết hàng loạt (ADMIN, ≤ 50; mỗi dòng qua đúng updateTask nên cùng khoá kỳ lương). Không nhận {@code links}. */
@Component
@RequiredArgsConstructor
public class BulkUpdateTool implements McpTool {

    private final McpScope scope;
    private final McpValidation validation;
    private final TaskBulkService taskBulkService;

    @Override
    public String name() {
        return "bulk_update";
    }

    @Override
    public String description() {
        // ≤ 450 characters with BulkItems' part (McpWriteToolsIntegrationTest.MAX_DESCRIPTION).
        return BulkItems.description("Sets the same details (deadline, type, money, notes, links, pay period) on tasks")
                + " Pass at least one field; fields cannot be cleared. Money and period freeze once the task's period is "
                + "locked or its editor paid.";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(McpArgs.concat(TaskWriteFields.delivery(TaskWriteFields.common()),
                "workspaceId", McpArgs.id("Workspace id from list_my_workspaces."),
                "items", BulkItems.schema())), "workspaceId", "items");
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
        String workspaceId = scope.requireWorkspace(context.caller(), McpArgs.string(args, "workspaceId"));
        BulkTaskUpdateRequest request = validation.valid(BulkTaskUpdateRequest.builder()
                .items(BulkItems.parse(args))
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
                .payrollPeriodId(McpArgs.string(args, "payrollPeriodId"))
                .build());
        return taskBulkService.update(context.caller().userId(), workspaceId, request);
    }
}
