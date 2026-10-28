package xyz.hustlytasker.review.service.impl;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.response.TaskClientNoteResponse;
import xyz.hustlytasker.review.entity.TaskClientNote;
import xyz.hustlytasker.review.repository.TaskClientNoteRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UX core-flow B2 — the notes are read under the task read's own guard (TaskAccessGuard at MEMBER, as GET /tasks/{id}); a
 * refusal there reaches the caller unchanged and nothing is read. The rows are scoped by the task's own workspace.
 */
class TaskClientNoteServiceImplTest {

    private final TaskAccessGuard guard = mock(TaskAccessGuard.class);
    private final TaskClientNoteRepository notes = mock(TaskClientNoteRepository.class);
    // Start gate (V102): a mock that never gates — the gate itself is pinned by StartGateTest / StartGateIntegrationTest.
    private final xyz.hustlytasker.task.util.StartGate startGate = mock(xyz.hustlytasker.task.util.StartGate.class);
    private final TaskClientNoteServiceImpl service = new TaskClientNoteServiceImpl(guard, notes, startGate);

    @Test
    void aReaderOfTheTaskGetsItsNotesNewestFirst() {
        Task task = Task.builder().id("task-1").workspaceId("ws-1").build();
        when(guard.loadTaskForCaller("editor-1", "task-1", WorkspaceRole.MEMBER))
                .thenReturn(new TaskAccessGuard.TaskContext(task, WorkspaceRole.MEMBER, false));
        LocalDateTime at = LocalDateTime.of(2026, 10, 21, 9, 0);
        when(notes.findByWorkspaceIdAndTaskIdOrderByCreatedAtDescIdDesc("ws-1", "task-1")).thenReturn(List.of(
                TaskClientNote.builder().id("n-2").taskId("task-1").workspaceId("ws-1").source("PORTAL").body("Round two")
                        .versionNumber(2).createdAt(at).build(),
                TaskClientNote.builder().id("n-1").taskId("task-1").workspaceId("ws-1").source("PORTAL").body("Round one")
                        .versionNumber(1).createdAt(at.minusDays(1)).build()));

        List<TaskClientNoteResponse> out = service.list("editor-1", "task-1");

        assertEquals(List.of("n-2", "n-1"), out.stream().map(TaskClientNoteResponse::id).toList());
        assertEquals(2, out.get(0).versionNumber());
        assertEquals("PORTAL", out.get(0).source());
    }

    @Test
    void whoMayNotReadTheTaskGetsTheGuardsAnswer_andNothingIsRead() {
        when(guard.loadTaskForCaller("other-editor", "task-1", WorkspaceRole.MEMBER))
                .thenThrow(new AppException(ErrorCode.TASK_NOT_FOUND));

        AppException refused = assertThrows(AppException.class, () -> service.list("other-editor", "task-1"));

        assertEquals(ErrorCode.TASK_NOT_FOUND, refused.getErrorCode());
        verify(notes, never()).findByWorkspaceIdAndTaskIdOrderByCreatedAtDescIdDesc(anyString(), any());
    }
}
