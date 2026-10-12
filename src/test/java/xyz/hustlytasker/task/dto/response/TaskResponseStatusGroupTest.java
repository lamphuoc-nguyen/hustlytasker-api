package xyz.hustlytasker.task.dto.response;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import static org.junit.jupiter.api.Assertions.*;

/** Spec v2 §4: chi tiết và danh sách task đều mang nhóm trạng thái, suy từ {@link TaskStatusCatalog#groupOf}. */
class TaskResponseStatusGroupTest {

    private static Task task(String status) {
        return Task.builder().id("t-1").title("T").workspaceId("ws-1").status(status).build();
    }

    @Test
    void detailAndListItemCarryTheStatusGroup() {
        for (String status : TaskStatusCatalog.VALID) {
            String expected = TaskStatusCatalog.groupOf(status).name();
            assertEquals(expected, TaskResponse.fromEntity(task(status)).getStatusGroup(), status);
            assertEquals(expected, TaskListItemResponse.fromEntity(task(status)).getStatusGroup(), status);
        }
        assertEquals("CLIENT_REVIEW", TaskResponse.fromEntity(task(TaskStatusCatalog.REVIEW_A6)).getStatusGroup());
    }

    @Test
    void unknownStatusHasNoGroup() {
        assertNull(TaskResponse.fromEntity(task("HIDDEN")).getStatusGroup());
        assertNull(TaskListItemResponse.fromEntity(task(null)).getStatusGroup());
    }
}
