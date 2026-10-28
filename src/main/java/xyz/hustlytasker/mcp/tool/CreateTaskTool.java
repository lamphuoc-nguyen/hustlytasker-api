package xyz.hustlytasker.mcp.tool;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.task.util.TaskNotesHtml;
import xyz.hustlytasker.mcp.server.McpArgs;
import xyz.hustlytasker.mcp.server.McpCallContext;
import xyz.hustlytasker.mcp.server.McpIdempotency;
import xyz.hustlytasker.mcp.server.McpScope;
import xyz.hustlytasker.mcp.server.McpTool;
import xyz.hustlytasker.mcp.server.McpValidation;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.service.TaskService;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** BG7 E — tạo task (ADMIN, luật trong service) + {@code idempotencyKey} chống tạo trùng khi AI gửi lại (D-BG7-14). */
@Component
@RequiredArgsConstructor
public class CreateTaskTool implements McpTool {

    private final McpScope scope;
    private final McpValidation validation;
    private final McpIdempotency idempotency;
    private final TaskService taskService;

    @Override
    public String name() {
        return "create_task";
    }

    @Override
    public String description() {
        return "Creates a task in a workspace (workspace admins only), optionally assigned right away and linked to a client "
                + "(use the clientId of an existing task). Always pass a new idempotencyKey you generate (e.g. a UUID) for each "
                + "task: resending the same key within 24 hours returns the task already created, never a duplicate. "
                + McpArgs.RETURNS_TASK;
    }

    @Override
    public Map<String, Object> inputSchema() {
        return McpArgs.object(McpArgs.props(McpArgs.concat(TaskWriteFields.single(),
                "workspaceId", McpArgs.id("Workspace id from list_my_workspaces."),
                "clientId", McpArgs.integer("Client (project) id.", 1, Integer.MAX_VALUE),
                "assigneeId", McpArgs.id("User id to assign now (see list_members)."),
                "kind", McpArgs.enumOf("Task kind (default MEDIA).",
                        Arrays.stream(TaskKind.values()).map(Enum::name).collect(Collectors.toCollection(TreeSet::new))),
                "idempotencyKey", Map.of("type", "string", "pattern", "^[A-Za-z0-9._:-]{1,64}$",
                        "description", "Your own unique key for this creation (1-64 letters, digits, . _ : -)."))),
                "workspaceId", "title");
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public Object call(McpCallContext context) {
        Map<String, Object> args = context.arguments();
        String userId = context.caller().userId();
        String workspaceId = scope.requireWorkspace(context.caller(), McpArgs.string(args, "workspaceId"));
        String kind = McpArgs.string(args, "kind");
        CreateTaskRequest request = validation.valid(CreateTaskRequest.builder()
                .title(McpArgs.string(args, "title"))
                .clientId(McpArgs.integer(args, "clientId"))
                .assigneeId(McpArgs.string(args, "assigneeId"))
                .kind(kind == null ? null : TaskKind.valueOf(kind))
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
                .collectFilesLink(McpArgs.string(args, "collectFilesLink"))
                .references(McpArgs.string(args, "references"))
                .resources(McpArgs.string(args, "resources"))
                .payrollPeriodId(McpArgs.string(args, "payrollPeriodId"))
                .build());
        String key = McpArgs.string(args, "idempotencyKey");
        if (key == null) {
            return taskService.createTask(userId, workspaceId, request);
        }
        TaskResponse[] created = new TaskResponse[1];
        McpIdempotency.Outcome outcome = idempotency.once(userId, key, () -> {
            created[0] = taskService.createTask(userId, workspaceId, request);
            return created[0].getId();
        });
        return outcome.replayed() ? taskService.getTask(userId, scope.requireTask(context.caller(), outcome.id())) : created[0];
    }
}
