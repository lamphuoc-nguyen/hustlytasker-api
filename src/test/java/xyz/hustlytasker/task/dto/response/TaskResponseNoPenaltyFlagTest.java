package xyz.hustlytasker.task.dto.response;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Round A2 (owner Q3, 2026-10-12): penalty points are out of the system, so a task read and a task list item no longer carry
 * the legacy {@code isPenalized} flag. Round E (owner decision 2026-10-13): V86 drops the column, and the entity no longer maps
 * it either.
 */
class TaskResponseNoPenaltyFlagTest {

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private static Task task() {
        return Task.builder().id("t-1").title("T").workspaceId("ws-1").status(TaskStatusCatalog.IN_PROGRESS).build();
    }

    @Test
    void taskReadAndListItem_carryNoPenaltyFlag() {
        JsonNode detail = MAPPER.valueToTree(TaskResponse.fromEntity(task()));
        JsonNode item = MAPPER.valueToTree(TaskListItemResponse.fromEntity(task()));

        assertEquals("t-1", detail.path("id").asString(), "sanity: the detail is serialised");
        assertEquals("t-1", item.path("id").asString(), "sanity: the list item is serialised");
        for (JsonNode json : new JsonNode[]{detail, item}) {
            assertFalse(json.has("isPenalized"), json.toString());
            assertFalse(json.has("penalized"), json.toString());
        }
    }

    @Test
    void theTaskEntityNoLongerMapsThePenaltyFlag() {
        assertFalse(Arrays.stream(Task.class.getDeclaredFields())
                .anyMatch(f -> f.getName().toLowerCase().contains("penal")), "Task has no penalty field (V86 dropped the column)");
    }
}
