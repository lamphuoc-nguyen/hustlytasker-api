package xyz.hustlytasker.task.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.TaskStatusHistoryResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Outcome;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Source;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SwitchCode;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Spec v2 §14 — the staff read of a task's status history. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskStatusHistoryServiceImplTest {

    private static final String TASK_ID = "task-1";

    @Mock private TaskAccessGuard taskAccessGuard;
    @Mock private TaskStatusHistoryRepository historyRepository;
    @Mock private UserRepository userRepository;

    private TaskStatusHistoryServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new TaskStatusHistoryServiceImpl(taskAccessGuard, historyRepository, userRepository);
        User admin = User.builder().id("admin-1").username("an.nguyen").nickname("An").build();
        when(userRepository.findAllById(any())).thenReturn(List.of(admin));
        when(historyRepository.findByTaskIdOrderByCreatedAtAsc(TASK_ID)).thenReturn(List.of(
                TaskStatusHistory.builder().id("h-1").taskId(TASK_ID).fromStatus("A2").toStatus("A5")
                        .changedByUserId("admin-1").source(Source.INTERNAL).trigger(Trigger.GUIDED_BUTTON)
                        .actorType(ActorType.USER).createdAt(LocalDateTime.of(2026, 10, 1, 9, 0)).build(),
                TaskStatusHistory.builder().id("h-2").taskId(TASK_ID).fromStatus("A5").toStatus("A6")
                        .changedByGuestSessionId("g-1").source(Source.GUEST).trigger(Trigger.CLIENT_REQUEST_CHANGES)
                        .switchCode(SwitchCode.C2).actorType(ActorType.CLIENT).actorName("Client Co")
                        .actorEmail("client@example.com").createdAt(LocalDateTime.of(2026, 10, 1, 10, 0)).build(),
                TaskStatusHistory.builder().id("h-3").taskId(TASK_ID).fromStatus("A6").toStatus("A7")
                        .outcome(Outcome.SKIPPED).skipReason(SkipReason.SWITCH_OFF).changedByUserId("editor-1")
                        .source(Source.SYSTEM).trigger(Trigger.VIDEO_READY).switchCode(SwitchCode.T3)
                        .actorType(ActorType.SYSTEM).assetId("asset-1").versionId("v-2").versionNumber(2)
                        .createdAt(LocalDateTime.of(2026, 10, 1, 11, 0)).build()));
    }

    private void caller(boolean admin) {
        Task task = Task.builder().id(TASK_ID).workspaceId("ws-1").build();
        when(taskAccessGuard.loadTaskForCaller("caller", TASK_ID, WorkspaceRole.MEMBER))
                .thenReturn(new TaskAccessGuard.TaskContext(task, admin ? WorkspaceRole.ADMIN : WorkspaceRole.MEMBER, admin));
    }

    @Test
    void aManagerSeesEveryRowWithItsCodesNamesAndTheClientsEmail() {
        caller(true);

        List<TaskStatusHistoryResponse> rows = service.getStatusHistory("caller", TASK_ID);

        assertEquals(3, rows.size());
        assertEquals("An", rows.get(0).actorName(), "a staff row is named from the user's current display name");
        assertEquals("GUIDED_BUTTON", rows.get(0).trigger());
        assertEquals("CHANGED", rows.get(0).outcome());

        assertEquals("Client Co", rows.get(1).actorName(), "a client row keeps the snapshot");
        assertEquals("client@example.com", rows.get(1).actorEmail());
        assertEquals("C2", rows.get(1).switchCode());
        assertEquals("CLIENT", rows.get(1).actorType());

        TaskStatusHistoryResponse skip = rows.get(2);
        assertEquals("SKIPPED", skip.outcome());
        assertEquals("SWITCH_OFF", skip.skipReason());
        assertEquals("T3", skip.switchCode());
        assertEquals("v-2", skip.versionId());
        assertEquals(2, skip.versionNumber());
        assertNull(skip.actorName(), "a user who no longer exists stays unnamed rather than failing the read");
    }

    @Test
    void anEditorSeesTheRowsButNotTheClientsEmail() {
        caller(false);

        List<TaskStatusHistoryResponse> rows = service.getStatusHistory("caller", TASK_ID);

        assertEquals(3, rows.size());
        assertEquals("Client Co", rows.get(1).actorName());
        assertNull(rows.get(1).actorEmail());
    }

    @Test
    void someoneWhoCannotSeeTheTaskGetsTheSameAnswerAsForAMissingTask() {
        when(taskAccessGuard.loadTaskForCaller("outsider", TASK_ID, WorkspaceRole.MEMBER))
                .thenThrow(new AppException(ErrorCode.TASK_NOT_FOUND));

        AppException e = assertThrows(AppException.class, () -> service.getStatusHistory("outsider", TASK_ID));
        assertEquals(ErrorCode.TASK_NOT_FOUND, e.getErrorCode());
        verify(historyRepository, never()).findByTaskIdOrderByCreatedAtAsc(any());
    }

    // ================================================================================ W7: the review player's read of one cut

    @Test
    void theReviewPlayerReadsTheRowsOfOneCutMappedLikeTheTaskEndpoint() {
        caller(true);
        when(historyRepository.findForAsset(TASK_ID, "asset-1")).thenReturn(List.of(
                TaskStatusHistory.builder().id("h-2").taskId(TASK_ID).fromStatus("A5").toStatus("A6")
                        .source(Source.GUEST).trigger(Trigger.CLIENT_REQUEST_CHANGES).switchCode(SwitchCode.C2)
                        .actorType(ActorType.CLIENT).actorName("Client Co").actorEmail("client@example.com")
                        .assetId("asset-1").createdAt(LocalDateTime.of(2026, 10, 1, 10, 0)).build(),
                TaskStatusHistory.builder().id("h-4").taskId(TASK_ID).fromStatus("A6").toStatus("A7")
                        .changedByUserId("admin-1").source(Source.INTERNAL).trigger(Trigger.DRAG)
                        .actorType(ActorType.USER).createdAt(LocalDateTime.of(2026, 10, 1, 12, 0)).build()));

        List<TaskStatusHistoryResponse> rows = service.getStatusHistoryForAsset("caller", TASK_ID, "asset-1");

        assertEquals(2, rows.size());
        assertEquals("client@example.com", rows.get(0).actorEmail(), "managers see the client's email here too");
        assertEquals("C2", rows.get(0).switchCode());
        assertEquals("An", rows.get(1).actorName(), "staff named as on the task endpoint");
        assertEquals("DRAG", rows.get(1).trigger());
        verify(historyRepository, never()).findByTaskIdOrderByCreatedAtAsc(any());
    }

    @Test
    void theReviewPlayerHidesTheClientsEmailFromAnEditor() {
        caller(false);
        when(historyRepository.findForAsset(TASK_ID, "asset-1")).thenReturn(List.of(
                TaskStatusHistory.builder().id("h-2").taskId(TASK_ID).fromStatus("A5").toStatus("A6")
                        .source(Source.GUEST).actorType(ActorType.CLIENT).actorName("Client Co")
                        .actorEmail("client@example.com").createdAt(LocalDateTime.of(2026, 10, 1, 10, 0)).build()));

        List<TaskStatusHistoryResponse> rows = service.getStatusHistoryForAsset("caller", TASK_ID, "asset-1");

        assertEquals("Client Co", rows.get(0).actorName());
        assertNull(rows.get(0).actorEmail());
    }

    @Test
    void aCallerWhoMayNotReadTheTaskGetsNoTaskRowsRatherThanAnError() {
        when(taskAccessGuard.loadTaskForCaller("folder-editor", TASK_ID, WorkspaceRole.MEMBER))
                .thenThrow(new AppException(ErrorCode.TASK_NOT_FOUND));

        assertEquals(List.of(), service.getStatusHistoryForAsset("folder-editor", TASK_ID, "asset-1"));
        verify(historyRepository, never()).findForAsset(any(), any());
    }

    @Test
    void anyOtherRefusalStillRefuses() {
        when(taskAccessGuard.loadTaskForCaller("caller", TASK_ID, WorkspaceRole.MEMBER))
                .thenThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));

        AppException e = assertThrows(AppException.class,
                () -> service.getStatusHistoryForAsset("caller", TASK_ID, "asset-1"));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, e.getErrorCode());
    }

    @Test
    void staffNamesUseTheNicknameElseTheUsernameAndSkipUnknownIds() {
        User plain = User.builder().id("u-2").username("binh.tran").nickname(" ").build();
        User admin = User.builder().id("admin-1").username("an.nguyen").nickname("An").build();
        when(userRepository.findAllById(any())).thenReturn(List.of(admin, plain));

        java.util.Map<String, String> names = service.staffNames(java.util.Arrays.asList("admin-1", "u-2", "gone", null));

        assertEquals("An", names.get("admin-1"));
        assertEquals("binh.tran", names.get("u-2"));
        assertNull(names.get("gone"));
        assertEquals(java.util.Map.of(), service.staffNames(List.of()));
    }
}
