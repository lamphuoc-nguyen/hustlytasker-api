package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import static org.junit.jupiter.api.Assertions.*;

/**
 * G4: 2 guard bảo mật thật của D1 (message #36 và #37, H3 + HT-016). A3 chốt giữ FSM permissive, nên
 * đây mới là phần duy nhất của D1 thực sự chặn được thứ gì — test theo đúng trục đó, không test bảng
 * transition (bảng đó hiện là tài liệu, canTransition luôn true).
 */
class TaskTransitionGuardTest {

    private final TaskTransitionGuard guard = new TaskTransitionGuard();

    private Task taskAssignedTo(String assigneeId) {
        return Task.builder().id("t1").assigneeId(assigneeId).status(TaskStatusCatalog.IN_PROGRESS).build();
    }

    @Test
    void canTransitionIsPermissiveByDesign() {
        // A3(b): bảng transition §2 là mô tả thực trạng, chưa từng được enforce trên production.
        assertTrue(guard.canTransition(TaskStatusCatalog.OVERDUE, TaskStatusCatalog.COMPLETED));
        assertTrue(guard.canTransition(null, TaskStatusCatalog.IN_PROGRESS));
    }

    @Test
    void adminMayMoveAnyTaskIntoAnyStatus() {
        Task other = taskAssignedTo("editor-1");
        assertDoesNotThrow(() -> guard.ensureCallerAllowed("admin-1", WorkspaceRole.ADMIN, other, TaskStatusCatalog.COMPLETED));
        assertDoesNotThrow(() -> guard.ensureCallerAllowed("owner-1", WorkspaceRole.OWNER, other, TaskStatusCatalog.REVIEW_A5));
    }

    @Test
    void nonAdminCannotTouchSomeoneElsesTask() {
        Task other = taskAssignedTo("editor-1");
        AppException ex = assertThrows(AppException.class,
                () -> guard.ensureCallerAllowed("editor-2", WorkspaceRole.MEMBER, other, TaskStatusCatalog.IN_PROGRESS));
        assertEquals(ErrorCode.TASK_NOT_ASSIGNEE, ex.getErrorCode());
    }

    @Test
    void nonAdminCannotTouchUnassignedTask() {
        AppException ex = assertThrows(AppException.class,
                () -> guard.ensureCallerAllowed("editor-1", WorkspaceRole.MEMBER, taskAssignedTo(null), TaskStatusCatalog.IN_PROGRESS));
        assertEquals(ErrorCode.TASK_NOT_ASSIGNEE, ex.getErrorCode());
    }

    @Test
    void assigneeMayMoveOwnTaskWithinNonTerminalStatuses() {
        Task own = taskAssignedTo("editor-1");
        assertDoesNotThrow(() -> guard.ensureCallerAllowed("editor-1", WorkspaceRole.MEMBER, own, TaskStatusCatalog.IN_PROGRESS));
        assertDoesNotThrow(() -> guard.ensureCallerAllowed("editor-1", WorkspaceRole.MEMBER, own, TaskStatusCatalog.REVISION));
    }

    @Test
    void assigneeCannotMoveOwnTaskIntoTerminalStatus() {
        Task own = taskAssignedTo("editor-1");
        for (String terminal : TaskStatusCatalog.TERMINAL) {
            AppException ex = assertThrows(AppException.class,
                    () -> guard.ensureCallerAllowed("editor-1", WorkspaceRole.MEMBER, own, terminal),
                    "status terminal phải bị chặn: " + terminal);
            assertEquals(ErrorCode.TASK_ADMIN_ONLY_STATUS, ex.getErrorCode());
        }
    }

    @Test
    void assigneeCannotMoveOwnTaskIntoClientFacingStatus() {
        Task own = taskAssignedTo("editor-1");
        for (String clientFacing : TaskStatusCatalog.CLIENT_FACING) {
            AppException ex = assertThrows(AppException.class,
                    () -> guard.ensureCallerAllowed("editor-1", WorkspaceRole.MEMBER, own, clientFacing),
                    "status client-facing phải bị chặn: " + clientFacing);
            assertEquals(ErrorCode.TASK_ADMIN_ONLY_STATUS, ex.getErrorCode());
        }
    }
}
