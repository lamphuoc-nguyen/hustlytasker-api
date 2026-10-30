package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The Start gate's rule (CONTRACT "Who is gated") and its locked shapes, without a database. */
class StartGateTest {

    private static final String WS = "ws-1";
    private static final String EDITOR = "editor-1";
    private static final String ADMIN = "admin-1";

    private final AutomationSwitches switches = mock(AutomationSwitches.class);
    private final WorkspaceMemberRepository members = mock(WorkspaceMemberRepository.class);
    private final TaskManagerResolver managers = mock(TaskManagerResolver.class);
    private final StartGate gate = new StartGate(switches, members, managers);

    private void switchOn(boolean on) {
        AutomationSwitches.Switches d = AutomationSwitches.Switches.defaults(WS);
        when(switches.of(WS)).thenReturn(new AutomationSwitches.Switches(WS, d.moveToReviewWhenReady(),
                d.moveOnClientChanges(), d.markOverdueAndRemind(), d.advanceParentOnOutputsApproved(),
                d.reopenAfterClientFeedback(), d.reopenAfterClientFeedbackSince(), d.autoSubmitRevisedVersions(),
                d.lockStatusForEditors(), d.idleReminders(), on));
    }

    private static Task task(String status, String assignee) {
        return Task.builder().id("t-1").workspaceId(WS).title("Cut A").kind(TaskKind.MEDIA).status(status)
                .assigneeId(assignee).managerId(ADMIN).notesEn("brief").fileLink("https://x.example/f")
                .wageVND(new BigDecimal("500000")).value(new BigDecimal("500000")).jobPriceUSD(new BigDecimal("120"))
                .submitNote("note").deadline(LocalDateTime.of(2026, 12, 31, 18, 0)).isArchived(false).version(3).build();
    }

    @Test
    void theAssignedEditorOfANotStartedTask_isGated_onlyWhileTheSwitchIsOn() {
        switchOn(true);
        assertTrue(gate.isLocked(EDITOR, WorkspaceRole.MEMBER, task(TaskStatusCatalog.ASSIGNED, EDITOR)));
        assertTrue(gate.isLocked(EDITOR, WorkspaceRole.MEMBER, task(TaskStatusCatalog.ASSIGNED_LEGACY, EDITOR)));
        switchOn(false);
        assertFalse(gate.isLocked(EDITOR, WorkspaceRole.MEMBER, task(TaskStatusCatalog.ASSIGNED, EDITOR)));
    }

    @Test
    void startedArchivedOrSomeoneElsesTask_isNeverGated_andTheSwitchIsNotEvenRead() {
        switchOn(true);
        for (String status : List.of(TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.OVERDUE,
                TaskStatusCatalog.COMPLETED, TaskStatusCatalog.WAITING_FOR_ASSIGN)) {
            assertFalse(gate.isLocked(EDITOR, WorkspaceRole.MEMBER, task(status, EDITOR)), status);
        }
        assertFalse(gate.isLocked("other", WorkspaceRole.MEMBER, task(TaskStatusCatalog.ASSIGNED, EDITOR)));
        assertFalse(gate.isLocked(EDITOR, WorkspaceRole.MEMBER, task(TaskStatusCatalog.WAITING_FOR_ASSIGN, null)));
        Task archived = task(TaskStatusCatalog.ASSIGNED, EDITOR);
        archived.setIsArchived(true);
        assertFalse(gate.isLocked(EDITOR, WorkspaceRole.MEMBER, archived));
        assertFalse(gate.isLocked(EDITOR, null, task(TaskStatusCatalog.ASSIGNED, EDITOR)), "not a member: nothing to gate");
        verify(switches, never()).of(anyString());
    }

    @Test
    void ownerSupervisorAndTheTasksManager_areNeverGated() {
        switchOn(true);
        assertFalse(gate.isLocked(ADMIN, WorkspaceRole.ADMIN, task(TaskStatusCatalog.ASSIGNED, ADMIN)));
        assertFalse(gate.isLocked("owner", WorkspaceRole.OWNER, task(TaskStatusCatalog.ASSIGNED, "owner")));
        // The Manager counts as the manager rule counts one (TaskManagerResolver.canBeManager).
        Task managed = task(TaskStatusCatalog.ASSIGNED, EDITOR);
        managed.setManagerId(EDITOR);
        when(managers.canBeManager(EDITOR, WS)).thenReturn(true);
        assertFalse(gate.isLocked(EDITOR, WorkspaceRole.MEMBER, managed));
        // A stale managerId (no longer a Manager by the rule) gives nothing.
        when(managers.canBeManager(EDITOR, WS)).thenReturn(false);
        assertTrue(gate.isLocked(EDITOR, WorkspaceRole.MEMBER, managed));
    }

    @Test
    void requireOpen_is403_1550_forTheGatedCaller() {
        switchOn(true);
        Task t = task(TaskStatusCatalog.ASSIGNED, EDITOR);
        AppException e = assertThrows(AppException.class,
                () -> gate.requireOpen(new TaskAccessGuard.TaskContext(t, WorkspaceRole.MEMBER, false), EDITOR));
        assertEquals(ErrorCode.TASK_START_REQUIRED_TO_VIEW, e.getErrorCode());
        assertEquals(1550, e.getErrorCode().getCode());
        assertEquals(403, e.getErrorCode().getHttpStatus().value());
        gate.requireOpen(new TaskAccessGuard.TaskContext(t, WorkspaceRole.ADMIN, true), EDITOR);
    }

    @Test
    void theRoleIsReadOnlyForTheCallersOwnNotStartedTask_andTheSwitchOncePerWorkspace() {
        switchOn(true);
        when(members.findByUserIdAndWorkspaceId(EDITOR, WS)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(EDITOR).workspaceId(WS).role(WorkspaceRole.MEMBER).build()));
        Task mine = task(TaskStatusCatalog.ASSIGNED, EDITOR);
        Task second = task(TaskStatusCatalog.ASSIGNED, EDITOR);
        second.setId("t-2");
        Task started = task(TaskStatusCatalog.IN_PROGRESS, EDITOR);
        started.setId("t-3");

        assertEquals(Set.of("t-1", "t-2"), gate.lockedIds(EDITOR, List.of(mine, second, started)));
        verify(members, times(1)).findByUserIdAndWorkspaceId(EDITOR, WS);
        verify(switches, times(1)).of(WS);

        assertFalse(gate.isLocked(EDITOR, started));
        verify(members, times(1)).findByUserIdAndWorkspaceId(any(), any());
    }

    @Test
    void theLockedShapes_carryIdentityStatusPeopleDatesAndVersion_only() {
        Task t = task(TaskStatusCatalog.ASSIGNED, EDITOR);
        TaskResponse view = StartGate.lockedView(t);
        assertTrue(view.isContentLocked());
        assertEquals("Cut A", view.getTitle());
        assertEquals(TaskStatusCatalog.ASSIGNED, view.getStatus());
        assertEquals(3, view.getVersion());
        assertEquals(EDITOR, view.getAssigneeId());
        assertEquals(ADMIN, view.getManagerId());
        assertNull(view.getNotesEn());
        assertNull(view.getFileLink());
        assertNull(view.getWageVND());
        assertNull(view.getValue());
        assertNull(view.getJobPriceUSD());
        assertNull(view.getSubmitNote());
        assertNull(view.getType());
        assertTrue(view.getPropertySet().isEmpty());
        assertTrue(view.getResourceItems().isEmpty());

        TaskListItemResponse row = StartGate.lockedListItem(t);
        assertTrue(row.isContentLocked());
        assertEquals("Cut A", row.getTitle());
        assertNull(row.getNotesEn());
        assertNull(row.getWageVND());
        assertNull(row.getRawFootageUrl());
        assertTrue(row.getTags().isEmpty());
        assertFalse(TaskResponse.fromEntity(t).isContentLocked(), "everyone else: false");
    }
}
