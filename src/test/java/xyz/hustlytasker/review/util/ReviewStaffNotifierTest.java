package xyz.hustlytasker.review.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §11 + §15 — the review module's staff notices: one per person per event, never the actor, and a notice that
 * cannot be written is logged and skipped without taking the others (or the action) down.
 */
class ReviewStaffNotifierTest {

    private NotificationRepository notificationRepository;
    private NotificationEmailGate emailGate;
    private ApplicationEventPublisher eventPublisher;
    private ReviewStaffNotifier notifier;

    @BeforeEach
    void setUp() {
        notificationRepository = mock(NotificationRepository.class);
        emailGate = mock(NotificationEmailGate.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        notifier = new ReviewStaffNotifier(notificationRepository, emailGate, eventPublisher, transactionManager);
        when(notificationRepository.saveAndFlush(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private static ReviewStaffNotifier.Notice notice(String userId, String title, boolean email) {
        return ReviewStaffNotifier.Notice.builder().userId(userId).type(NotificationType.TASK_STATUS_CHANGED)
                .title(title).body("body").taskId("task-1").email(email).build();
    }

    @Test
    void oneNoticePerPersonTheFirstOneWins() {
        notifier.send(List.of(notice("a", "revoked", true), notice("b", "revoked", true), notice("a", "moved", true)));

        ArgumentCaptor<ReviewStaffNotifier.ReviewStaffNoticesEvent> event =
                ArgumentCaptor.forClass(ReviewStaffNotifier.ReviewStaffNoticesEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        List<ReviewStaffNotifier.Notice> sent = event.getValue().notices();
        assertEquals(2, sent.size());
        assertEquals("revoked", sent.get(0).title());
        assertEquals("b", sent.get(1).userId());
    }

    @Test
    void nothingToSendPublishesNothing() {
        notifier.send(List.of());
        notifier.send(null);

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void theActorIsNeverAmongTheRecipients() {
        assertEquals(List.of("manager", "admin"),
                ReviewStaffNotifier.without(java.util.Arrays.asList("manager", "editor", null, "admin", "manager"), "editor"));
    }

    /** §15: a broken recipient is logged and skipped; the next one still gets theirs, with the email when asked. */
    @Test
    void aNoticeThatCannotBeWrittenDoesNotStopTheOthers() {
        when(notificationRepository.saveAndFlush(argThat((Notification n) -> n != null && "gone".equals(n.getUserId()))))
                .thenThrow(new IllegalStateException("FK Notification_userId_fkey"));

        notifier.onNotices(new ReviewStaffNotifier.ReviewStaffNoticesEvent(List.of(
                notice("gone", "t", true), notice("manager", "t", true), notice("editor", "t", false))));

        verify(notificationRepository, times(3)).saveAndFlush(any(Notification.class));
        verify(emailGate, times(1)).maybeSend(argThat((Notification n) -> "manager".equals(n.getUserId())));
        verify(emailGate, never()).maybeSend(argThat((Notification n) -> "editor".equals(n.getUserId())));
    }
}
