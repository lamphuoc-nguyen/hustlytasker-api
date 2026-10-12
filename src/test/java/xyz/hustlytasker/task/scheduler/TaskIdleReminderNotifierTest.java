package xyz.hustlytasker.task.scheduler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.CreateNotificationParams;
import xyz.hustlytasker.notification.service.NotificationActionsService;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository.Claimed;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository.Rule;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §7.3 T5 / §11 last row (W5-B) — who a T5 reminder goes to and what it says: T5a (manager, A2/A4/A7), T5b
 * (editor, A3/A6), T5c (manager, A5 — and the client-answered A5), one row per person, English text with Vietnam time,
 * a failed row does not stop the others (§15).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskIdleReminderNotifierTest {

    /** 07:00 in the app's zone (UTC here, like production) = 14:00 in Vietnam. */
    private static final LocalDateTime ENTERED = LocalDateTime.of(2026, 10, 3, 7, 0);
    private static final LocalDateTime NOW = ENTERED.plusDays(2).plusHours(3);

    @Mock private NotificationActionsService notificationActionsService;
    @Mock private TaskManagerResolver taskManagerResolver;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;

    @InjectMocks
    private TaskIdleReminderNotifier notifier;

    @BeforeEach
    void setUp() {
        notifier.stampZone = ZoneId.of("UTC");
        when(taskManagerResolver.managersOf("ws-1", null, "boss")).thenReturn(List.of("boss"));
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId("editor-1", "ws-1")).thenReturn(true);
    }

    private static Claimed claimed(String status, String clientReview, Rule rule, int days) {
        return new Claimed("t1", "Clip A", status, "ws-1", "October", "editor-1", "boss", null, clientReview, ENTERED, ENTERED,
                rule, days);
    }

    private List<CreateNotificationParams> sent(int expected) {
        ArgumentCaptor<CreateNotificationParams> captor = ArgumentCaptor.forClass(CreateNotificationParams.class);
        verify(notificationActionsService, times(expected)).createInternal(captor.capture());
        return captor.getAllValues();
    }

    /** AC43 / T5a — A2 waits for the manager: the manager (only), one row, in English with Vietnam time. */
    @Test
    void managerReviewRemindsTheManagerInEnglishWithVietnamTime_T5a_AC43() {
        int written = notifier.remind(claimed(TaskStatusCatalog.REVIEW_A2, null, Rule.MANAGER_REVIEW, 1), NOW);

        assertEquals(1, written);
        CreateNotificationParams row = sent(1).get(0);
        assertEquals("boss", row.userId());
        assertEquals(NotificationType.TASK_IDLE_REMINDER, row.type());
        assertEquals("t1", row.taskId());
        assertNull(row.actorId(), "nobody acted — the cron did");
        assertEquals(TaskIdleReminderNotifier.TITLE_REVIEW, row.title());
        assertEquals("Clip A (October) has been waiting for your review for 2 days (since 03 Oct 2026, 14:00). "
                + "Status: Submitted for review.", row.body());
        assertEquals("{\"idleRule\":\"MANAGER_REVIEW\",\"days\":1}", row.metadata());
        verify(workspaceMemberRepository, never()).existsByUserIdAndWorkspaceId(anyString(), anyString());
    }

    /** T5a for A4 and A7 too — each named by its English UI label, never the Vietnamese status string. */
    @Test
    void managerReviewNamesA4AndA7ByTheirEnglishLabels_T5a() {
        notifier.remind(claimed(TaskStatusCatalog.REVIEW_A4, null, Rule.MANAGER_REVIEW, 1), NOW);
        notifier.remind(claimed(TaskStatusCatalog.REVIEW_A7, null, Rule.MANAGER_REVIEW, 1), NOW);

        List<CreateNotificationParams> rows = sent(2);
        assertTrue(rows.get(0).body().endsWith("Status: Internal feedback fixed."), rows.get(0).body());
        assertTrue(rows.get(1).body().endsWith("Status: Client feedback fixed."), rows.get(1).body());
        rows.forEach(r -> assertFalse(r.body().contains("Đã") || r.body().contains("feedback (khách)"), r.body()));
    }

    /** T5b — A3/A6 wait for the editor: the editor is reminded, the manager is not asked about. */
    @Test
    void editorFixRemindsTheEditorOnly_T5b() {
        notifier.remind(claimed(TaskStatusCatalog.REVIEW_A6, null, Rule.EDITOR_FIX, 1), ENTERED.plusDays(1).plusMinutes(5));

        CreateNotificationParams row = sent(1).get(0);
        assertEquals("editor-1", row.userId());
        assertEquals(TaskIdleReminderNotifier.TITLE_FIX, row.title());
        assertEquals("Clip A (October) has been waiting for your fix for 1 day (since 03 Oct 2026, 14:00). "
                + "Status: Client requested changes.", row.body());
        verify(taskManagerResolver, never()).managersOf(any(), any(), any());
    }

    /** T5b — an editor who left the workspace is not told about it. */
    @Test
    void editorFixSkipsAnEditorWhoIsNoLongerAMember_T5b() {
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId("editor-1", "ws-1")).thenReturn(false);

        assertEquals(0, notifier.remind(claimed(TaskStatusCatalog.REVIEW_A3, null, Rule.EDITOR_FIX, 1), NOW));

        verify(notificationActionsService, never()).createInternal(any());
    }

    /** AC45 / T5c — A5 waits for the client: the manager, so they chase the client. */
    @Test
    void clientWaitRemindsTheManagerToFollowUp_T5c_AC45() {
        notifier.remind(claimed(TaskStatusCatalog.REVIEW_A5, "AWAITING", Rule.CLIENT, 3), ENTERED.plusDays(3).plusMinutes(10));

        CreateNotificationParams row = sent(1).get(0);
        assertEquals("boss", row.userId());
        assertEquals(TaskIdleReminderNotifier.TITLE_CLIENT, row.title());
        assertEquals("Clip A (October) has been waiting for the client's review for 3 days (since 03 Oct 2026, 14:00). "
                + "You may want to follow up with the client. Status: Sent to client.", row.body());
    }

    /**
     * T5c — A5 the client approved waits for the manager's Completed; the client asked for changes (C2 off) likewise. The
     * wait shown is the manager's, counted from the client's answer (W5 fix: the claimed wait start is the answer).
     */
    @Test
    void clientAnsweredTellsTheManagerWhatIsWaitingOnThem_T5c() {
        notifier.remind(claimed(TaskStatusCatalog.REVIEW_A5, "APPROVED", Rule.CLIENT_ANSWERED, 1), NOW);
        notifier.remind(claimed(TaskStatusCatalog.REVIEW_A5, "CHANGES", Rule.CLIENT_ANSWERED, 1), NOW);

        List<CreateNotificationParams> rows = sent(2);
        assertEquals(TaskIdleReminderNotifier.TITLE_CLIENT_APPROVED, rows.get(0).title());
        assertEquals("The client approved Clip A (October). Open the task to mark it Completed. It has been waiting for "
                + "you for 2 days (since 03 Oct 2026, 14:00). Status: Sent to client.", rows.get(0).body());
        assertEquals(TaskIdleReminderNotifier.TITLE_CLIENT_CHANGES, rows.get(1).title());
        assertTrue(rows.get(1).body().startsWith("The client requested changes on Clip A (October). Open the task to move "
                + "it on."), rows.get(1).body());
    }

    /** QA VQ-16 — the claimed row carries the picked Manager, and the manager rule is asked with it first. */
    @Test
    void thePickedManagerIsWhoTheReminderAsksFor_VQ16() {
        when(taskManagerResolver.managersOf("ws-1", "picked-1", "boss")).thenReturn(List.of("picked-1"));

        assertEquals(1, notifier.remind(new Claimed("t1", "Clip A", TaskStatusCatalog.REVIEW_A2, "ws-1", "October", "editor-1",
                "boss", "picked-1", null, ENTERED, ENTERED, Rule.MANAGER_REVIEW, 1), NOW));

        assertEquals("picked-1", sent(1).get(0).userId());
    }

    /** §11: one row per person — every OWNER/ADMIN when there is no assigner, never the same person twice. */
    @Test
    void everyManagerIsRemindedOnce() {
        when(taskManagerResolver.managersOf("ws-1", null, "boss")).thenReturn(List.of("owner-1", "admin-1", "owner-1"));

        assertEquals(2, notifier.remind(claimed(TaskStatusCatalog.REVIEW_A2, null, Rule.MANAGER_REVIEW, 1), NOW));

        List<CreateNotificationParams> rows = sent(2);
        assertEquals(List.of("owner-1", "admin-1"), rows.stream().map(CreateNotificationParams::userId).toList());
    }

    /** §15 — one person's row failing does not stop the next one. */
    @Test
    void aFailedRowDoesNotStopTheOthers() {
        when(taskManagerResolver.managersOf("ws-1", null, "boss")).thenReturn(List.of("owner-1", "admin-1"));
        when(notificationActionsService.createInternal(argThat(p -> p != null && "owner-1".equals(p.userId()))))
                .thenThrow(new RuntimeException("mail server down"));

        assertEquals(1, notifier.remind(claimed(TaskStatusCatalog.REVIEW_A2, null, Rule.MANAGER_REVIEW, 1), NOW));

        verify(notificationActionsService, times(2)).createInternal(any());
    }

    /** T5e — "for N days" is the whole days waited, never fewer than the threshold that made it due. */
    @Test
    void daysWaitedNeverReadsLessThanTheThreshold() {
        notifier.remind(claimed(TaskStatusCatalog.REVIEW_A2, null, Rule.MANAGER_REVIEW, 3), ENTERED.plusDays(3));
        notifier.remind(claimed(TaskStatusCatalog.REVIEW_A2, null, Rule.MANAGER_REVIEW, 1), ENTERED.plusDays(9).plusHours(23));

        List<CreateNotificationParams> rows = sent(2);
        assertTrue(rows.get(0).body().contains("for 3 days (since"), rows.get(0).body());
        assertTrue(rows.get(1).body().contains("for 9 days (since"), rows.get(1).body());
    }

    /**
     * V75 (owner decision 2026-10-08) — a wait that began before T5 was switched on is counted from the switch-on, but the
     * text tells how long the task has really waited, and since when.
     */
    @Test
    void aWaitOlderThanTheSwitchOnShowsWhenItReallyBegan() {
        LocalDateTime switchedOn = ENTERED.plusDays(6);
        notifier.remind(new Claimed("t1", "Clip A", TaskStatusCatalog.REVIEW_A2, "ws-1", "October", "editor-1", "boss", null, null,
                switchedOn, ENTERED, Rule.MANAGER_REVIEW, 1), switchedOn.plusDays(1).plusMinutes(2));

        assertEquals("Clip A (October) has been waiting for your review for 7 days (since 03 Oct 2026, 14:00). "
                + "Status: Submitted for review.", sent(1).get(0).body());
    }
}
