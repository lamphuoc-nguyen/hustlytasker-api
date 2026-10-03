package xyz.hustlytasker.task.dto.response;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spec v2 §4/Q4 (W1-B): detail and list items say whether the task counts toward pending pay — the same
 * {@link TaskStatusCatalog#pendingPay} payroll sums — so the screen can say "Task quá hạn chưa tính vào lương chờ".
 */
class TaskResponsePendingPayTest {

    private static Task task(String status) {
        return Task.builder().id("t-1").title("T").workspaceId("ws-1").status(status).build();
    }

    @Test
    void detailAndListItemCarryThePendingPayFlag() {
        for (String status : TaskStatusCatalog.VALID) {
            boolean expected = TaskStatusCatalog.pendingPay(status);
            assertEquals(expected, TaskResponse.fromEntity(task(status)).getPendingPay(), status);
            assertEquals(expected, TaskListItemResponse.fromEntity(task(status)).getPendingPay(), status);
        }
    }

    @Test
    void overdueIsFlaggedAsNotPendingPay_Q4() {
        assertFalse(TaskResponse.fromEntity(task(TaskStatusCatalog.OVERDUE)).getPendingPay());
        assertFalse(TaskListItemResponse.fromEntity(task(TaskStatusCatalog.OVERDUE)).getPendingPay());
        assertFalse(TaskResponse.fromEntity(task(TaskStatusCatalog.COMPLETED)).getPendingPay(), "Hoàn tất is locked pay");
        assertTrue(TaskResponse.fromEntity(task(TaskStatusCatalog.IN_PROGRESS)).getPendingPay());
    }
}
