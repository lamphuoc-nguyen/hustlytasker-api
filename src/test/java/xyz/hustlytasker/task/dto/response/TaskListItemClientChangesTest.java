package xyz.hustlytasker.task.dto.response;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * W7 — a list item says whether the client's request for changes is still open, so the board and the list hold the guided
 * "Submit for review" back by the same rule as the task view. Only the derived flag: the raw client mark stays off list
 * responses (A11 / F05-F9).
 */
class TaskListItemClientChangesTest {

    private static Task task(String clientReview) {
        return Task.builder().id("t-1").title("T").workspaceId("ws-1").status(TaskStatusCatalog.REVISION)
                .clientReview(clientReview).build();
    }

    @Test
    void onlyAnOpenRequestForChangesIsFlagged() {
        assertTrue(TaskListItemResponse.fromEntity(task("CHANGES")).isClientChangesOpen());
        for (String other : new String[]{null, "AWAITING", "APPROVED", "5 sao"}) {
            assertFalse(TaskListItemResponse.fromEntity(task(other)).isClientChangesOpen(), String.valueOf(other));
        }
    }
}
