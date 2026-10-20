package xyz.hustlytasker.task.dto.response;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.lang.reflect.Field;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UX core-flow B1 — a list item says whether the client's current mark is an approval, so a list can show "approved by the
 * client, waiting for Mark complete" without the raw {@code clientReview} ever leaving a list (A11 / F05-F9).
 */
class TaskListItemClientApprovedTest {

    private static Task task(String clientReview) {
        return Task.builder().id("t-1").title("T").workspaceId("ws-1").status(TaskStatusCatalog.REVIEW_A5)
                .clientReview(clientReview).build();
    }

    @Test
    void onlyAnApprovalIsFlagged_forAwaitingChangesApprovedAndNone() {
        assertTrue(TaskListItemResponse.fromEntity(task("APPROVED")).isClientApproved());
        for (String other : new String[]{null, "AWAITING", "CHANGES", "5 sao"}) {
            assertFalse(TaskListItemResponse.fromEntity(task(other)).isClientApproved(), String.valueOf(other));
        }
    }

    @Test
    void theTwoClientFlagsNeverHoldTogether() {
        for (String mark : new String[]{null, "AWAITING", "CHANGES", "APPROVED"}) {
            TaskListItemResponse item = TaskListItemResponse.fromEntity(task(mark));
            assertFalse(item.isClientApproved() && item.isClientChangesOpen(), String.valueOf(mark));
        }
    }

    /** The derived flags only: the list item still has no field carrying the raw mark. */
    @Test
    void theRawClientMarkStillNeverReachesAList() {
        assertTrue(Arrays.stream(TaskListItemResponse.class.getDeclaredFields()).map(Field::getName)
                .noneMatch(name -> name.equals("clientReview") || name.equals("clientFeedback")));
    }
}
