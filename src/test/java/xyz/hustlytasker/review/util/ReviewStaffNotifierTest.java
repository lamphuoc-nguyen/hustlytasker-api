package xyz.hustlytasker.review.util;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.notification.service.StaffNotifier;

import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * W5-A — the review module's staff notices take the ONE path ({@link StaffNotifier}); the §11 rules themselves are tested
 * on it ({@code StaffNotifierImplTest}). Here: every field reaches it unchanged, and nothing is published for nothing.
 */
class ReviewStaffNotifierTest {

    private final StaffNotifier staffNotifier = mock(StaffNotifier.class);
    private final ReviewStaffNotifier notifier = new ReviewStaffNotifier(staffNotifier);

    @Test
    @SuppressWarnings("unchecked")
    void everyFieldReachesTheOnePath() {
        notifier.send(List.of(ReviewStaffNotifier.Notice.builder().userId("manager").type(NotificationType.TASK_STATUS_CHANGED)
                .title("t").body("b").taskId("task-1").actorId("editor").email(true)
                .matrixEvent(AgencyNotificationEvent.CLIENT_LINK_REVOKED).profileId("agency").build()));

        ArgumentCaptor<Collection<StaffNotice>> sent = ArgumentCaptor.forClass(Collection.class);
        verify(staffNotifier).send(sent.capture());
        assertEquals(List.of(new StaffNotice("manager", NotificationType.TASK_STATUS_CHANGED, "t", "b", "task-1", "editor",
                true, AgencyNotificationEvent.CLIENT_LINK_REVOKED, "agency")), List.copyOf(sent.getValue()));
    }

    @Test
    void nothingToSendPublishesNothing() {
        notifier.send(List.of());
        notifier.send(null);

        verify(staffNotifier, never()).send(any());
    }

    @Test
    void theActorIsNeverAmongTheRecipients() {
        assertEquals(List.of("manager", "admin"),
                ReviewStaffNotifier.without(java.util.Arrays.asList("manager", "editor", null, "admin", "manager"), "editor"));
    }
}
