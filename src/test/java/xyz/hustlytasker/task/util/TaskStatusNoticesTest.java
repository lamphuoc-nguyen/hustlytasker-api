package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import xyz.hustlytasker.notification.StaffNoticeCapture;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.event.TaskCompletedEvent;
import xyz.hustlytasker.task.event.TaskFixConfirmedEvent;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §11 (W5-A) — the staff notices of the moments that happen on more than one path (11-4, 11-5, 11-6, 11-10,
 * 11-11), read through the real staff-notice path ({@link StaffNoticeCapture}: 11-G1 never the actor, 11-G2 one per
 * person), and the task-level events the client messages listen to.
 */
class TaskStatusNoticesTest {

    private static final String TASK = "task-1";
    private static final String EDITOR = "editor-1";
    private static final String MANAGER = "manager-1";
    private static final String ADMIN = "admin-1";

    private final TaskManagerResolver resolver = mock(TaskManagerResolver.class);
    private final TaskStatusHistoryRepository history = mock(TaskStatusHistoryRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-04T07:35:00Z"), ZoneOffset.UTC);
    private final StaffNoticeCapture capture = new StaffNoticeCapture();
    private TaskStatusNotices notices;

    @BeforeEach
    void setUp() {
        notices = capture.taskStatusNotices(resolver, history, users, publisher, clock);
        when(resolver.managersOf(any(Task.class))).thenReturn(List.of(MANAGER));
        when(users.findById(EDITOR)).thenReturn(Optional.of(User.builder().id(EDITOR).username("lan").displayName("Lan").build()));
    }

    private static Task task(String status) {
        return Task.builder().id(TASK).title("Promo").workspaceId("ws-1").profileId("agency-1").status(status)
                .assigneeId(EDITOR).assignedById(MANAGER).wageVND(new BigDecimal("1500000")).build();
    }

    /** 11-11 / AC16: the editor's "Congratulations" with the wage — App + email, the agency's "Task completed" row. */
    @Test
    void completionCarriesTheWageByAppAndEmail_11_11() {
        notices.send(notices.completed(task(TaskStatusCatalog.COMPLETED), "October", ADMIN, "Great job"));

        StaffNotice n = capture.delivered().get(0);
        assertEquals(EDITOR, n.userId());
        assertEquals(TaskStatusNotices.TITLE_COMPLETED, n.title());
        assertEquals("Congratulations! \"Promo\" in October was approved as Completed. Your wage for this task: "
                + "1,500,000 VND. Note: Great job", n.body());
        assertTrue(n.email());
        assertEquals(TASK, n.taskId());
        assertEquals(ADMIN, n.actorId());
        assertEquals(AgencyNotificationEvent.TASK_COMPLETED, n.matrixEvent());
        assertEquals("agency-1", n.profileId());
    }

    /**
     * 11-11 (W5 review fix): pay agreed in another currency (V64) is shown as agreed — the figure the editor sees on the
     * task — not the converted dong value; a dong pay still reads in VND.
     */
    @Test
    void completionShowsTheWageInTheCurrencyItWasAgreedIn_11_11() {
        Task usd = task(TaskStatusCatalog.COMPLETED);
        usd.setEditorCurrency("USD");
        usd.setEditorAmount(new BigDecimal("57.500000000000000000000000000000"));
        usd.setWageVND(new BigDecimal("1512250"));

        notices.send(notices.completed(usd, null, ADMIN, null));

        assertEquals("Congratulations! \"Promo\" was approved as Completed. Your wage for this task: 57.5 USD.",
                capture.delivered().get(0).body());

        Task vnd = task(TaskStatusCatalog.COMPLETED);
        vnd.setEditorCurrency("VND");
        vnd.setEditorAmount(new BigDecimal("1500000"));
        assertEquals("1,500,000 VND", TaskStatusNotices.agreedWage(vnd));
        Task legacy = task(TaskStatusCatalog.COMPLETED);
        legacy.setEditorAmount(null);
        assertEquals("1,500,000 VND", TaskStatusNotices.agreedWage(legacy));
    }

    /** 11-G1: an admin who completes a task assigned to themselves is the actor — no notice at all. */
    @Test
    void anAdminCompletingTheirOwnTaskIsNotTold_11G1() {
        Task own = task(TaskStatusCatalog.COMPLETED);
        own.setAssigneeId(ADMIN);

        notices.send(notices.completed(own, "October", ADMIN, null));

        assertTrue(capture.delivered().isEmpty());
    }

    /** AC6 / 11-4: feedback closed — the editor, App + email, told what to press next. */
    @Test
    void feedbackClosedTellsTheEditorByAppAndEmail_AC6() {
        notices.send(notices.feedbackClosed(task(TaskStatusCatalog.REVIEW_A3), MANAGER, null));

        StaffNotice n = capture.to(EDITOR).get(0);
        assertEquals(TaskStatusNotices.TITLE_FEEDBACK_CLOSED, n.title());
        assertTrue(n.body().contains("moved to Fixing internal feedback"), n.body());
        assertTrue(n.body().contains("Confirm fix done"), n.body());
        assertTrue(n.email());
        assertEquals(AgencyNotificationEvent.INTERNAL_CHANGES_REQUESTED, n.matrixEvent());
    }

    /** 11-5: the editor confirmed the internal fix — the managers, App + email; the editor (actor) never. */
    @Test
    void internalFixConfirmedTellsTheManagersNotTheEditor_11_5() {
        when(resolver.managersOf(any(Task.class))).thenReturn(List.of(MANAGER, EDITOR));

        notices.send(notices.fixConfirmed(task(TaskStatusCatalog.REVIEW_A4), TaskStatusCatalog.REVIEW_A4, EDITOR, null, false));

        List<StaffNotice> sent = capture.delivered();
        assertEquals(List.of(MANAGER), sent.stream().map(StaffNotice::userId).toList());
        assertEquals(TaskStatusNotices.TITLE_FIX_CONFIRMED, sent.get(0).title());
        assertEquals("Lan confirmed the internal feedback on \"Promo\" is fixed. The task moved to Internal feedback fixed: "
                + "review it, then Approve & send or close a new feedback round.", sent.get(0).body());
        assertTrue(sent.get(0).email());
        assertEquals(AgencyNotificationEvent.INTERNAL_REVIEW_REQUESTED, sent.get(0).matrixEvent());
    }

    /** 11-10: the client round's fix (A6 → A7), by T3 — the cut and the switch are named. */
    @Test
    void clientRoundFixByT3NamesTheCutAndTheSwitch_11_10() {
        notices.send(notices.fixConfirmed(task(TaskStatusCatalog.REVIEW_A7), TaskStatusCatalog.REVIEW_A7, EDITOR, 3, true));

        StaffNotice n = capture.to(MANAGER).get(0);
        assertEquals(TaskStatusNotices.TITLE_CLIENT_FIX_CONFIRMED, n.title());
        assertTrue(n.body().startsWith("Version 3 of \"Promo\" finished processing and was submitted automatically as the fix "
                + "for the client's feedback (T3)."), n.body());
        assertTrue(n.body().contains("Client feedback fixed"), n.body());
        assertTrue(n.email());
    }

    /** 11-6: sent to the client — the editor, App only, once for the whole send; never the editor who sent it. */
    @Test
    void sentToClientTellsTheEditorOncePerSend_11_6() {
        notices.send(notices.sentToClient(task(TaskStatusCatalog.REVIEW_A5), MANAGER, 3, null));
        notices.send(notices.sentToClient(task(TaskStatusCatalog.REVIEW_A5), EDITOR, 1, null));

        assertEquals(1, capture.sends().size(), "the editor who sent it themselves is not told (11-G1)");
        StaffNotice n = capture.delivered().get(0);
        assertEquals(TaskStatusNotices.TITLE_SENT_TO_CLIENT, n.title());
        assertEquals("\"Promo\" was sent to the client for review (3 videos). The task moved to Sent to client.", n.body());
        assertFalse(n.email(), "§11: App only");
        assertEquals(AgencyNotificationEvent.CLIENT_APPROVAL_REQUESTED, n.matrixEvent());
        assertEquals(NotificationType.TASK_STATUS_CHANGED, n.type());
    }

    /** Owner 2026-10-04: staff texts name statuses by their English UI labels — never a Vietnamese status string. */
    @Test
    void everyStatusHasItsEnglishUiLabel() {
        for (String status : TaskStatusCatalog.VALID) {
            String label = TaskStatusNotices.staffLabel(status);
            assertTrue(label.chars().allMatch(c -> c < 128), status + " -> " + label);
        }
        assertEquals("Submitted for review", TaskStatusNotices.staffLabel(TaskStatusCatalog.REVIEW_A2));
        assertEquals("Client requested changes", TaskStatusNotices.staffLabel(TaskStatusCatalog.REVIEW_A6));
        assertEquals("Overdue", TaskStatusNotices.staffLabel(TaskStatusCatalog.OVERDUE));
    }

    /** W5-A: the completion event says whether the client ever saw the task (W5-D sends "Completed" only then). */
    @Test
    void theCompletedEventSaysWhetherTheClientEverSawTheTask() {
        Task before = task(TaskStatusCatalog.REVIEW_A2);
        notices.publishCompleted(before, task(TaskStatusCatalog.COMPLETED), ADMIN, TaskStatusHistory.Trigger.BULK);
        before.setClientReview("APPROVED");
        notices.publishCompleted(before, task(TaskStatusCatalog.COMPLETED), ADMIN, TaskStatusHistory.Trigger.MANUAL);

        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(publisher, org.mockito.Mockito.times(2)).publishEvent(events.capture());
        TaskCompletedEvent never = (TaskCompletedEvent) events.getAllValues().get(0);
        TaskCompletedEvent shown = (TaskCompletedEvent) events.getAllValues().get(1);
        assertFalse(never.exposedToClient());
        assertEquals(TaskStatusHistory.Trigger.BULK, never.trigger());
        assertEquals(TaskStatusCatalog.REVIEW_A2, never.fromStatus());
        assertEquals(EDITOR, never.assigneeId());
        assertEquals(clock.instant(), never.completedAt());
        assertTrue(shown.exposedToClient());
    }

    @Test
    void aTaskOnceMovedIntoA5WasExposedEvenWithoutItsClientMark() {
        when(history.existsByTaskIdAndToStatus(TASK, TaskStatusCatalog.REVIEW_A5)).thenReturn(true);

        assertTrue(notices.exposedToClient(task(TaskStatusCatalog.REVIEW_A2)));
    }

    /** The fix-confirmed event: the client round only when A6 → A7. */
    @Test
    void theFixConfirmedEventMarksTheClientRound() {
        notices.publishFixConfirmed(task(TaskStatusCatalog.REVIEW_A7), TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7,
                EDITOR, null, TaskStatusHistory.Trigger.MANUAL, null);

        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        TaskFixConfirmedEvent fix = (TaskFixConfirmedEvent) event.getValue();
        assertTrue(fix.clientRound());
        assertEquals(EDITOR, fix.actorUserId());
        assertNull(fix.switchCode());
        assertFalse(new TaskFixConfirmedEvent("ws", TASK, TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A4, EDITOR,
                null, TaskStatusHistory.Trigger.GUIDED_BUTTON, null, clock.instant()).clientRound());
    }
}
