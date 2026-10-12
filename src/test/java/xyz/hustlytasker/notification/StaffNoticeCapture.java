package xyz.hustlytasker.notification;

import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.notification.service.StaffNotifier;
import xyz.hustlytasker.notification.service.impl.StaffNotifierImpl;
import xyz.hustlytasker.review.util.ReviewStaffNotifier;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStaffNotifier;
import xyz.hustlytasker.task.util.TaskStatusNotices;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.util.List;

import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * W5-A test helper — the REAL staff-notice path ({@link StaffNotifierImpl}, so 11-G1 "never the actor" and 11-G2 "one per
 * person" apply exactly as in production) up to the point where it hands the notices of one action to the after-commit
 * listener. Unit tests read what would be delivered with {@link #delivered()} (every send) or {@link #sends()} (per send),
 * without a database.
 */
public final class StaffNoticeCapture {

    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final StaffNotifier staffNotifier = new StaffNotifierImpl(mock(NotificationRepository.class),
            mock(NotificationEmailGate.class), mock(AgencyNotificationDefaults.class), publisher,
            mock(PlatformTransactionManager.class));

    public StaffNotifier staffNotifier() {
        return staffNotifier;
    }

    public TaskStaffNotifier taskStaffNotifier() {
        return new TaskStaffNotifier(staffNotifier);
    }

    public ReviewStaffNotifier reviewStaffNotifier() {
        return new ReviewStaffNotifier(staffNotifier);
    }

    /** The task module's notice builder over this path; its own events go to {@code eventPublisher}. */
    public TaskStatusNotices taskStatusNotices(TaskManagerResolver resolver, TaskStatusHistoryRepository history,
                                               UserRepository users, ApplicationEventPublisher eventPublisher,
                                               Clock clock) {
        return new TaskStatusNotices(resolver, taskStaffNotifier(), history, users, eventPublisher, clock);
    }

    /** One list per {@code send} (= one action), after 11-G1/11-G2. */
    public List<List<StaffNotice>> sends() {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(publisher, atLeast(0)).publishEvent(events.capture());
        return events.getAllValues().stream()
                .filter(StaffNotifier.StaffNoticesEvent.class::isInstance)
                .map(e -> ((StaffNotifier.StaffNoticesEvent) e).notices())
                .toList();
    }

    /** Every notice that would be written, in order. */
    public List<StaffNotice> delivered() {
        return sends().stream().flatMap(List::stream).toList();
    }

    /** The notices to one person. */
    public List<StaffNotice> to(String userId) {
        return delivered().stream().filter(n -> userId.equals(n.userId())).toList();
    }
}
