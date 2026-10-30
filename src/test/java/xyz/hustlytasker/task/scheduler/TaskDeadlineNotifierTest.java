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
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §11 cron rows (W2): who hears about a deadline — D1/E2 editor + manager (AC5), D2 manager + the editor only when
 * the task waits on them (AC23/AC24), the editor's 24h/1h reminders on two types (AC25); one notice per person; a failed
 * notice does not stop the others (§15).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskDeadlineNotifierTest {

    /** V108: stored as UTC — 18:00 in Vietnam, 12:00 in London (BST). */
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 10, 5, 11, 0);

    @Mock private NotificationActionsService notificationActionsService;
    @Mock private TaskManagerResolver taskManagerResolver;
    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private UserRepository userRepository;

    @InjectMocks
    private TaskDeadlineNotifier notifier;

    @BeforeEach
    void setUp() {
        when(workspaceRepository.findById("ws-1")).thenReturn(Optional.of(Workspace.builder().name("Tháng 10").build()));
        when(userRepository.findById("editor-1")).thenReturn(Optional.of(User.builder().id("editor-1").username("an")
                .displayName("An Nguyen").build()));
    }

    private static Task task(String status) {
        return Task.builder().id("t1").title("Clip A").workspaceId("ws-1").status(status).deadline(DEADLINE)
                .assigneeId("editor-1").assignedById("boss").build();
    }

    private Map<String, CreateNotificationParams> sent(int expected) {
        ArgumentCaptor<CreateNotificationParams> captor = ArgumentCaptor.forClass(CreateNotificationParams.class);
        verify(notificationActionsService, times(expected)).createInternal(captor.capture());
        return captor.getAllValues().stream().collect(Collectors.toMap(CreateNotificationParams::userId, Function.identity()));
    }

    @Test
    void e2TellsTheEditorAndEveryManagerThatStartWasNeverPressed_AC5() {
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of("owner-1", "admin-1"));

        notifier.productionOverdue(task(TaskStatusCatalog.OVERDUE), TaskStatusCatalog.ASSIGNED);

        Map<String, CreateNotificationParams> sent = sent(3);
        CreateNotificationParams editor = sent.get("editor-1");
        assertEquals(NotificationType.TASK_OVERDUE, editor.type());
        assertEquals("t1", editor.taskId());
        assertTrue(editor.body().contains("before you pressed Start"), editor.body());
        // 11-G4 (W5-A) + V108: the deadline in the recipient's zone (none set: Vietnam), English format, labelled.
        assertTrue(editor.body().contains("05 Oct 2026, 18:00 (GMT+7)"), editor.body());
        assertNull(editor.actorId(), "nobody acted — the cron did");
        CreateNotificationParams manager = sent.get("owner-1");
        assertEquals(NotificationType.TASK_OVERDUE, manager.type());
        assertTrue(manager.body().startsWith("An Nguyen never pressed Start"), manager.body());
        assertEquals("editor-1", manager.actorId());
        assertTrue(manager.metadata().contains("OVERDUE_D1"));
        assertTrue(sent.containsKey("admin-1"));
    }

    @Test
    void d1FromInProgressDoesNotTalkAboutStart() {
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of("boss"));

        notifier.productionOverdue(task(TaskStatusCatalog.OVERDUE), TaskStatusCatalog.IN_PROGRESS);

        Map<String, CreateNotificationParams> sent = sent(2);
        assertTrue(!sent.get("editor-1").body().contains("Start"));
        assertTrue(!sent.get("boss").body().contains("Start"));
    }

    @Test
    void anEditorWhoIsAlsoTheManagerGetsOneNotice_S11() {
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of("editor-1"));

        notifier.productionOverdue(task(TaskStatusCatalog.OVERDUE), TaskStatusCatalog.IN_PROGRESS);

        Map<String, CreateNotificationParams> sent = sent(1);
        assertTrue(sent.get("editor-1").body().startsWith("Your task"), "the editor's own wording wins");
    }

    @Test
    void d2WaitingOnTheManagerTellsOnlyTheManager_AC23() {
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of("boss"));

        notifier.reviewOverdue(task(TaskStatusCatalog.REVIEW_A2));

        Map<String, CreateNotificationParams> sent = sent(1);
        CreateNotificationParams manager = sent.get("boss");
        assertEquals(TaskDeadlineNotifier.TITLE_REVIEW_OVERDUE, manager.title());
        assertTrue(manager.body().contains("Its status and pay are unchanged"), manager.body());
        assertTrue(manager.body().contains("while in Submitted for review"), manager.body());
        assertTrue(manager.metadata().contains("OVERDUE_D2"));
    }

    @Test
    void d2WaitingOnTheEditorTellsBoth_AC24() {
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of("boss"));
        for (String status : List.of(TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVISION)) {
            org.mockito.Mockito.clearInvocations(notificationActionsService);

            notifier.reviewOverdue(task(status));

            Map<String, CreateNotificationParams> sent = sent(2);
            assertTrue(sent.get("editor-1").body().contains("is waiting for your fix"), status);
            assertTrue(sent.containsKey("boss"), status);
        }
    }

    @Test
    void theTwoRemindersHaveTheirOwnTypes_AC25() {
        notifier.reminder(task(TaskStatusCatalog.IN_PROGRESS), TaskDeadlines.Reminder.EARLY);
        notifier.reminder(task(TaskStatusCatalog.IN_PROGRESS), TaskDeadlines.Reminder.LATE);

        ArgumentCaptor<CreateNotificationParams> captor = ArgumentCaptor.forClass(CreateNotificationParams.class);
        verify(notificationActionsService, times(2)).createInternal(captor.capture());
        CreateNotificationParams early = captor.getAllValues().get(0);
        CreateNotificationParams late = captor.getAllValues().get(1);
        assertEquals(NotificationType.TASK_DEADLINE_APPROACHING, early.type());
        assertEquals(NotificationType.TASK_DEADLINE_IMMINENT, late.type());
        assertEquals("editor-1", early.userId());
        assertTrue(early.body().contains("is due 05 Oct 2026, 18:00 (GMT+7)"), early.body());
        assertTrue(late.metadata().contains("REMIND_1H"));
    }

    @Test
    void aFailedNoticeDoesNotStopTheOthers_S15() {
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of("boss"));
        when(notificationActionsService.createInternal(argThat(p -> p != null && "editor-1".equals(p.userId()))))
                .thenThrow(new IllegalStateException("mail down"));

        notifier.productionOverdue(task(TaskStatusCatalog.OVERDUE), TaskStatusCatalog.IN_PROGRESS);

        verify(notificationActionsService).createInternal(argThat(p -> p != null && "boss".equals(p.userId())));
    }

    /** V108: each recipient reads the deadline in their own zone (User.timeZone), labelled with its offset. */
    @Test
    void eachRecipientReadsTheDeadlineInTheirOwnZone() {
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of("boss-london"));
        when(userRepository.findById("boss-london")).thenReturn(Optional.of(User.builder().id("boss-london")
                .username("boss").timeZone("Europe/London").build()));

        notifier.productionOverdue(task(TaskStatusCatalog.OVERDUE), TaskStatusCatalog.IN_PROGRESS);

        Map<String, CreateNotificationParams> sent = sent(2);
        assertTrue(sent.get("editor-1").body().contains("(05 Oct 2026, 18:00 (GMT+7))"), sent.get("editor-1").body());
        assertTrue(sent.get("boss-london").body().contains("(05 Oct 2026, 12:00 (GMT+1))"), sent.get("boss-london").body());
        assertTrue(sent.get("boss-london").metadata().contains("\"deadline\":\"2026-10-05T11:00:00Z\""),
                sent.get("boss-london").metadata());
    }

    /** V108: an all-day deadline is shown as its date only; the zone is named when it is not the reader's. */
    @Test
    void anAllDayDeadlineShowsItsDateOnly() {
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of("boss-london"));
        when(userRepository.findById("boss-london")).thenReturn(Optional.of(User.builder().id("boss-london")
                .username("boss").timeZone("Europe/London").build()));
        Task allDay = task(TaskStatusCatalog.OVERDUE);
        TaskDeadlines.apply(allDay, TaskDeadlines.parse(null, "2026-10-05", true, "Asia/Ho_Chi_Minh", TaskDeadlines.ZONE));

        notifier.productionOverdue(allDay, TaskStatusCatalog.IN_PROGRESS);

        Map<String, CreateNotificationParams> sent = sent(2);
        assertTrue(sent.get("editor-1").body().contains("passed its deadline (05 Oct 2026)."), sent.get("editor-1").body());
        assertTrue(sent.get("boss-london").body().contains("passed its deadline (05 Oct 2026 (Asia/Ho_Chi_Minh))."),
                sent.get("boss-london").body());
    }
}
