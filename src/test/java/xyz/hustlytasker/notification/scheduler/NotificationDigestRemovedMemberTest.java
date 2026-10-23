// Same package as NotificationDigestScheduler: sendDigest and the D13 setter are package-private there.
package xyz.hustlytasker.notification.scheduler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.notification.entity.EmailDigestMode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationPreference;
import xyz.hustlytasker.notification.repository.NotificationPreferenceRepository;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.util.NotificationUnsubscribeTokenUtil;
import xyz.hustlytasker.user.entity.User;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UX core-flow D13 — the hourly/daily digest emails no row of a task whose folder no longer has the person (removed from
 * the folder or the agency, or locked): those rows are left out of the email and marked with the batch, so they never come
 * back and never hold the 50-row cap. Rows without a task, and rows of tasks the person is still on, go as before.
 */
class NotificationDigestRemovedMemberTest {

    private static final String EDITOR = "editor";

    private NotificationRepository notificationRepository;
    private EmailService emailService;
    private NotificationDigestScheduler scheduler;

    @BeforeEach
    void setUp() {
        notificationRepository = mock(NotificationRepository.class);
        NotificationPreferenceRepository preferenceRepository = mock(NotificationPreferenceRepository.class);
        xyz.hustlytasker.user.repository.UserRepository userRepository = mock(xyz.hustlytasker.user.repository.UserRepository.class);
        emailService = mock(EmailService.class);
        NotificationUnsubscribeTokenUtil tokens = mock(NotificationUnsubscribeTokenUtil.class);
        scheduler = new NotificationDigestScheduler(notificationRepository, preferenceRepository, userRepository, emailService,
                tokens, Clock.fixed(Instant.parse("2026-10-21T05:00:00Z"), ZoneOffset.UTC), mock(ScheduledJobLock.class));
        ReflectionTestUtils.setField(scheduler, "digestBatchSize", 50);
        ReflectionTestUtils.setField(scheduler, "quietHoursZone", "Asia/Ho_Chi_Minh");
        ReflectionTestUtils.setField(scheduler, "webBaseUrl", "http://localhost:3000");

        when(preferenceRepository.findDigestSubscribers(EmailDigestMode.HOURLY)).thenReturn(List.of(
                NotificationPreference.builder().userId(EDITOR).emailDigestMode(EmailDigestMode.HOURLY).build()));
        when(userRepository.findById(EDITOR)).thenReturn(Optional.of(
                User.builder().id(EDITOR).username(EDITOR).email("editor@example.com").build()));
        when(tokens.mint(EDITOR)).thenReturn("token");
    }

    private static Notification row(String id, String title, String taskId) {
        return Notification.builder().id(id).userId(EDITOR).title(title).body("body").taskId(taskId).build();
    }

    @SuppressWarnings("unchecked")
    private List<String> markedIds() {
        ArgumentCaptor<Collection<String>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(notificationRepository).markEmailDelivered(ids.capture(), any());
        return List.copyOf(ids.getValue());
    }

    @Test
    void rowsOfATaskThePersonWasRemovedFromAreLeftOut_andStillMarked() {
        when(notificationRepository.findUndeliveredForDigest(eq(EDITOR), any())).thenReturn(List.of(
                row("n1", "Task completed", "task-left"),
                row("n2", "Task overdue", "task-kept"),
                row("n3", "Agency invite", null),
                row("n4", "Feedback closed", "task-left")));
        java.util.List<String> asked = new java.util.ArrayList<>();
        scheduler.setTaskNoticeAudience((userId, taskId) -> {
            asked.add(taskId);
            return !"task-left".equals(taskId);
        });

        scheduler.sendDigest(EmailDigestMode.HOURLY);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> lines = ArgumentCaptor.forClass(List.class);
        verify(emailService).sendNotificationDigestEmail(eq("editor@example.com"), eq(EmailDigestMode.HOURLY), lines.capture(),
                anyString());
        assertEquals(List.of("Task overdue — body", "Agency invite — body"), lines.getValue());
        assertEquals(List.of("n1", "n2", "n3", "n4"), markedIds(), "the left-out rows are marked with the batch");
        assertEquals(List.of("task-left", "task-kept"), asked, "asked once per task");
    }

    @Test
    void aBatchOfOnlySuchRowsSendsNoEmail_andIsMarked() {
        when(notificationRepository.findUndeliveredForDigest(eq(EDITOR), any())).thenReturn(List.of(
                row("n1", "Task completed", "task-left")));
        scheduler.setTaskNoticeAudience((userId, taskId) -> false);

        scheduler.sendDigest(EmailDigestMode.HOURLY);

        verify(emailService, never()).sendNotificationDigestEmail(any(), any(), any(), any());
        assertEquals(List.of("n1"), markedIds());
    }

    @Test
    void withoutAnAudienceEveryRowGoes_asBefore() {
        when(notificationRepository.findUndeliveredForDigest(eq(EDITOR), any())).thenReturn(List.of(
                row("n1", "Task completed", "task-left")));

        scheduler.sendDigest(EmailDigestMode.HOURLY);

        verify(emailService).sendNotificationDigestEmail(eq("editor@example.com"), eq(EmailDigestMode.HOURLY),
                eq(List.of("Task completed — body")), anyString());
        assertEquals(List.of("n1"), markedIds());
    }
}
