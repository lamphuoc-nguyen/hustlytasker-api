package xyz.hustlytasker.notification.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.AgencyNotificationChannel;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.notification.service.StaffNotifier;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §11 general rules (W5-A) on the ONE staff-notice path: 11-G1 never the actor, 11-G2 one notice per person, 11-G3
 * a failed notice is logged and skipped without taking the others down, and the agency matrix (VX-E18) deciding in-app and
 * email per notice — locked rows always send.
 */
class StaffNotifierImplTest {

    private NotificationRepository notificationRepository;
    private NotificationEmailGate emailGate;
    private AgencyNotificationDefaults defaults;
    private ApplicationEventPublisher eventPublisher;
    private StaffNotifierImpl notifier;

    @BeforeEach
    void setUp() {
        notificationRepository = mock(NotificationRepository.class);
        emailGate = mock(NotificationEmailGate.class);
        defaults = mock(AgencyNotificationDefaults.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        notifier = new StaffNotifierImpl(notificationRepository, emailGate, defaults, eventPublisher, transactionManager);
        when(notificationRepository.saveAndFlush(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));
        when(defaults.allows(any(), any(), any())).thenReturn(true);
    }

    private static StaffNotice notice(String userId, String title, boolean email) {
        return StaffNotice.builder().userId(userId).type(NotificationType.TASK_STATUS_CHANGED)
                .title(title).body("body").taskId("task-1").email(email).build();
    }

    private List<StaffNotice> published() {
        ArgumentCaptor<StaffNotifier.StaffNoticesEvent> event = ArgumentCaptor.forClass(StaffNotifier.StaffNoticesEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        return event.getValue().notices();
    }

    @Test
    void oneNoticePerPersonTheFirstOneWins_11G2() {
        notifier.send(List.of(notice("a", "revoked", true), notice("b", "revoked", true), notice("a", "moved", true)));

        List<StaffNotice> sent = published();
        assertEquals(2, sent.size());
        assertEquals("revoked", sent.get(0).title());
        assertEquals("b", sent.get(1).userId());
    }

    @Test
    void theActorIsNeverNotifiedOfTheirOwnAction_11G1() {
        notifier.send(List.of(
                notice("admin", "completed", true).toBuilder().actorId("admin").build(),
                notice("editor", "completed", true).toBuilder().actorId("admin").build()));

        assertEquals(List.of("editor"), published().stream().map(StaffNotice::userId).toList());
    }

    @Test
    void aSystemNoticeToTheApproverIsKept_11_7() {
        // T1's NEEDS_SENDER names no actor: the system tells the person whose approval could not complete the send.
        notifier.send(List.of(notice("approver", "needs sender", false)));

        assertEquals(1, published().size());
    }

    @Test
    void nothingToSendPublishesNothing() {
        notifier.send(List.of());
        notifier.send(null);
        notifier.send(Arrays.asList(null, notice(null, "nobody", false), notice("me", "self", false).toBuilder().actorId("me").build()));

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void withoutDropsTheActorNullsAndDuplicates() {
        assertEquals(List.of("manager", "admin"),
                StaffNotifier.without(Arrays.asList("manager", "editor", null, "admin", "manager"), "editor"));
    }

    /** 11-G3 / §15: a broken recipient is logged and skipped; the next one still gets theirs, with the email when asked. */
    @Test
    void aNoticeThatCannotBeWrittenDoesNotStopTheOthers_11G3() {
        when(notificationRepository.saveAndFlush(argThat((Notification n) -> n != null && "gone".equals(n.getUserId()))))
                .thenThrow(new IllegalStateException("FK Notification_userId_fkey"));

        notifier.onStaffNotices(new StaffNotifier.StaffNoticesEvent(List.of(
                notice("gone", "t", true), notice("manager", "t", true), notice("editor", "t", false))));

        verify(notificationRepository, times(3)).saveAndFlush(any(Notification.class));
        verify(emailGate, times(1)).maybeSend(argThat((Notification n) -> "manager".equals(n.getUserId())));
        verify(emailGate, never()).maybeSend(argThat((Notification n) -> "editor".equals(n.getUserId())));
    }

    /** 11-G3: an email that blows up never costs the person their in-app row, nor the next person theirs. */
    @Test
    void aFailingEmailKeepsTheInAppRow_11G3() {
        when(emailGate.maybeSend(argThat((Notification n) -> n != null && "manager".equals(n.getUserId()))))
                .thenThrow(new IllegalStateException("mail relay down"));

        notifier.onStaffNotices(new StaffNotifier.StaffNoticesEvent(List.of(
                notice("manager", "t", true), notice("admin", "t", true))));

        verify(notificationRepository, times(2)).saveAndFlush(any(Notification.class));
        verify(emailGate).maybeSend(argThat((Notification n) -> "admin".equals(n.getUserId())));
    }

    @Test
    void theRowCarriesTheTaskToOpen() {
        notifier.onStaffNotices(new StaffNotifier.StaffNoticesEvent(List.of(notice("editor", "t", false))));

        verify(notificationRepository).saveAndFlush(argThat((Notification n) -> "task-1".equals(n.getTaskId())
                && !n.isArchived() && !n.isRead()));
    }

    /** VX-E18: in-app off, email on — the row is written out of the inbox (archived + read), for the email alone. */
    @Test
    void theAgencyMatrixDecidesEachChannel() {
        when(defaults.allows(eq("agency"), eq(AgencyNotificationEvent.TASK_COMPLETED), eq(AgencyNotificationChannel.IN_APP)))
                .thenReturn(false);
        StaffNotice completed = notice("editor", "Task completed", true).toBuilder()
                .matrixEvent(AgencyNotificationEvent.TASK_COMPLETED).profileId("agency").build();

        notifier.onStaffNotices(new StaffNotifier.StaffNoticesEvent(List.of(completed)));

        ArgumentCaptor<Notification> row = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository).saveAndFlush(row.capture());
        assertTrue(row.getValue().isArchived());
        assertTrue(row.getValue().isRead());
        verify(emailGate).maybeSend(row.getValue());
    }

    @Test
    void bothChannelsOffSendsNothing() {
        when(defaults.allows(eq("agency"), eq(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED), any())).thenReturn(false);
        StaffNotice feedback = notice("editor", "The client requested changes", false).toBuilder()
                .matrixEvent(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED).profileId("agency").build();

        notifier.onStaffNotices(new StaffNotifier.StaffNoticesEvent(List.of(feedback)));

        verify(notificationRepository, never()).saveAndFlush(any(Notification.class));
        verify(emailGate, never()).maybeSend(any(Notification.class));
    }

    @Test
    void aNoticeOutsideTheMatrixAlwaysGoes() {
        when(defaults.allows(any(), any(), any())).thenReturn(false);

        notifier.onStaffNotices(new StaffNotifier.StaffNoticesEvent(List.of(notice("uploader", "v3 is ready", true))));

        verify(notificationRepository).saveAndFlush(any(Notification.class));
        verify(emailGate).maybeSend(any(Notification.class));
        verify(defaults, never()).allows(any(), any(), any());
    }

    @Test
    void anEmailIsSentOnlyWhenTheNoticeAsksForIt() {
        notifier.onStaffNotices(new StaffNotifier.StaffNoticesEvent(List.of(notice("editor", "t", false))));

        verify(emailGate, never()).maybeSend(any(Notification.class));
        assertFalse(org.mockito.Mockito.mockingDetails(emailGate).getInvocations().stream().findAny().isPresent());
    }

    /**
     * UX core-flow BE-FU (CO-19, owner decision D8 "no email"): an in-app-only notice is written to the bell with the marker
     * the digest query leaves out, and never goes to the email gate — even if a caller also asked for an email.
     */
    @Test
    void anInAppOnlyNoticeIsMarkedForTheDigest_andNeverEmailed() {
        StaffNotice b3 = notice("editor", "Anna left a comment", true).toBuilder()
                .type(NotificationType.TASK_COMMENT).inAppOnly(true)
                .matrixEvent(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED).profileId("agency").build();

        notifier.onStaffNotices(new StaffNotifier.StaffNoticesEvent(List.of(b3, notice("manager", "t", true))));

        ArgumentCaptor<Notification> rows = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository, times(2)).saveAndFlush(rows.capture());
        Notification inAppOnly = rows.getAllValues().get(0);
        assertEquals(NotificationRepository.IN_APP_ONLY_METADATA, inAppOnly.getMetadata());
        assertFalse(inAppOnly.isArchived(), "in the inbox");
        assertEquals(null, inAppOnly.getEmailSentAt(), "not settled as sent: the Notification log reads NOT_SENT");
        assertEquals(null, rows.getAllValues().get(1).getMetadata(), "every other notice: no marker, digest as before");
        verify(emailGate, never()).maybeSend(argThat((Notification n) -> "editor".equals(n.getUserId())));
        verify(emailGate).maybeSend(argThat((Notification n) -> "manager".equals(n.getUserId())));
    }

    /** The builder and the 9-argument constructor (every other sender) leave a notice digest-eligible, as before. */
    @Test
    void aNoticeIsNotInAppOnlyUnlessItSaysSo() {
        assertFalse(notice("editor", "t", true).inAppOnly());
        assertFalse(new StaffNotice("editor", NotificationType.TASK_STATUS_CHANGED, "t", "b", "task-1", null, true, null, null)
                .inAppOnly());
    }

    /**
     * The event registry stores {@link StaffNotifier.StaffNoticesEvent} as JSON and may replay it after a restart: the flag
     * survives the round trip, and an event stored before the flag existed reads as an ordinary notice.
     */
    @Test
    void theFlagSurvivesTheEventRegistry_andAnOlderStoredEventStillReads() {
        tools.jackson.databind.ObjectMapper json = new tools.jackson.databind.ObjectMapper();
        StaffNotice b3 = notice("editor", "Anna left a comment", false).toBuilder().inAppOnly(true).build();

        StaffNotifier.StaffNoticesEvent back = json.readValue(
                json.writeValueAsString(new StaffNotifier.StaffNoticesEvent(List.of(b3))), StaffNotifier.StaffNoticesEvent.class);
        assertEquals(List.of(b3), back.notices());

        String before = "{\"notices\":[{\"userId\":\"editor\",\"type\":\"TASK_COMMENT\",\"title\":\"t\",\"body\":\"b\","
                + "\"taskId\":\"task-1\",\"actorId\":null,\"email\":false,\"matrixEvent\":\"CLIENT_FEEDBACK_RECEIVED\","
                + "\"profileId\":\"agency\"}]}";
        StaffNotice old = json.readValue(before, StaffNotifier.StaffNoticesEvent.class).notices().get(0);
        assertEquals("editor", old.userId());
        assertFalse(old.inAppOnly());
    }

    /**
     * UX core-flow D13: a person no longer on the task's folder (removed from it or from the agency, or locked) gets neither
     * the row nor the email of a notice about that task — asked when the notice is delivered. The others still get theirs,
     * and a notice that names no task is not concerned.
     */
    @Test
    void aTaskNoticeSkipsSomeoneNoLongerOnTheFolder_theOthersAndTasklessNoticesStillGo_D13() {
        java.util.List<String[]> asked = new java.util.ArrayList<>();
        notifier.setTaskNoticeAudience((userId, taskId) -> {
            asked.add(new String[]{userId, taskId});
            return !"removed".equals(userId);
        });

        notifier.onStaffNotices(new StaffNotifier.StaffNoticesEvent(List.of(
                notice("removed", "Task completed", true),
                notice("manager", "Task completed", true),
                notice("removed", "Not about a task", true).toBuilder().taskId(null).build())));

        ArgumentCaptor<Notification> rows = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository, times(2)).saveAndFlush(rows.capture());
        assertEquals(List.of("manager", "removed"), rows.getAllValues().stream().map(Notification::getUserId).toList());
        assertEquals(List.of("Task completed", "Not about a task"),
                rows.getAllValues().stream().map(Notification::getTitle).toList());
        verify(emailGate, never()).maybeSend(argThat((Notification n) -> n != null && n.getTaskId() != null
                && "removed".equals(n.getUserId())));
        // Asked once per notice that names a task, with the task — never for the taskless one.
        assertEquals(2, asked.size());
        assertTrue(asked.stream().allMatch(pair -> "task-1".equals(pair[1])));
    }

    /** D13: without an answer (a path built by hand, as in the other tests here) every notice goes, as before. */
    @Test
    void withoutAnAudienceEveryNoticeGoes_D13() {
        notifier.onStaffNotices(new StaffNotifier.StaffNoticesEvent(List.of(notice("anyone", "t", false))));

        verify(notificationRepository).saveAndFlush(any(Notification.class));
    }
}
