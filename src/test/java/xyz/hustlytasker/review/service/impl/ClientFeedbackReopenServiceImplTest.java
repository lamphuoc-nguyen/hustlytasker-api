package xyz.hustlytasker.review.service.impl;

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
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService.Window;
import xyz.hustlytasker.review.util.ReviewStaffNotifier;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.tenant.service.AutomationSwitches;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §7.2 T2 (V5a) without Docker — what one fire of the timer does: the move as V5 does it (AC31), the R12 / AC34 /
 * AC52 switch checks at fire time, a newer comment restarting the 30 minutes, the races of §15 (AC32/AC33: a client click
 * won — one skip row, R8), R7 retries, and the client page's {@code reopensAt}. The window SQL itself is pinned by
 * ClientFeedbackReopenIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClientFeedbackReopenServiceImplTest {

    private static final String WS = "ws-1";
    private static final String TASK = "task-1";
    private static final String ASSET = "asset-1";
    private static final String VERSION = "version-3";
    private static final String COMMENT = "comment-9";
    private static final String EDITOR = "editor-1";
    private static final String MANAGER = "manager-1";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 10, 10, 18, 0);
    /** 07:35 UTC = 14:35 in Vietnam; the server zone is UTC, as in production. */
    private static final Instant NOW = Instant.parse("2026-10-04T07:35:00Z");
    private static final LocalDateTime LAST_COMMENT = LocalDateTime.of(2026, 10, 4, 7, 5);

    @Mock private ClientFeedbackWindows windows;
    @Mock private xyz.hustlytasker.review.repository.ShareLinkRepository shareLinkRepository;
    @Mock private TaskRepository taskRepository;
    @Mock private ReviewVersionRepository versionRepository;
    @Mock private ReviewAssetRepository assetRepository;
    @Mock private AutomationSwitches automationSwitches;
    @Mock private TaskStatusRecorder taskStatusRecorder;
    @Mock private TaskManagerResolver taskManagerResolver;
    @Mock private ReviewStaffNotifier staffNotifier;
    @Mock private org.springframework.context.ApplicationEventPublisher eventPublisher;
    @Mock private Clock clock;

    @InjectMocks
    private ClientFeedbackReopenServiceImpl service;

    private Task task;
    private final Window due = new Window(TASK, WS, COMMENT, LAST_COMMENT, ASSET, VERSION);

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(NOW);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        task(TaskStatusCatalog.REVIEW_A5, "AWAITING");
        when(taskRepository.findByIdAndWorkspaceId(TASK, WS)).thenAnswer(inv -> Optional.of(task));
        when(taskRepository.casUpdateStatus(eq(TASK), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
        when(automationSwitches.of(WS)).thenReturn(switches(true, true));
        when(windows.open(TASK, LocalDateTime.ofInstant(NOW, ZoneOffset.UTC))).thenReturn(Optional.of(due));
        when(versionRepository.findById(VERSION)).thenReturn(Optional.of(
                ReviewVersion.builder().id(VERSION).assetId(ASSET).versionNumber(3).build()));
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of(MANAGER, EDITOR));
        when(taskStatusRecorder.skipped(any(), any())).thenReturn(true);
    }

    private void task(String status, String clientReview) {
        task = Task.builder().id(TASK).workspaceId(WS).title("Promo").status(status).assigneeId(EDITOR)
                .assignedById(MANAGER).deadline(DEADLINE).clientReview(clientReview).version(7).isArchived(false)
                .profileId("profile-1").build();
    }

    /** T2 stored on, C2 as given, T2 counting since a fixed time. */
    private static AutomationSwitches.Switches switches(boolean t2, boolean c2) {
        AutomationSwitches.Switches d = AutomationSwitches.Switches.defaults(WS);
        return new AutomationSwitches.Switches(WS, true, c2, true, false, t2,
                t2 ? LocalDateTime.of(2026, 10, 1, 0, 0) : null, false, false, d.idleReminders());
    }

    private TaskStatusChange changedRow() {
        ArgumentCaptor<TaskStatusChange> row = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(taskStatusRecorder).changed(row.capture());
        return row.getValue();
    }

    private TaskStatusChange skippedRow(SkipReason reason) {
        ArgumentCaptor<TaskStatusChange> row = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(taskStatusRecorder).skipped(row.capture(), eq(reason));
        return row.getValue();
    }

    @SuppressWarnings("unchecked")
    private List<ReviewStaffNotifier.Notice> notices() {
        ArgumentCaptor<Collection<ReviewStaffNotifier.Notice>> sent = ArgumentCaptor.forClass(Collection.class);
        verify(staffNotifier).send(sent.capture());
        return List.copyOf(sent.getValue());
    }

    private void assertNothingMoved() {
        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        verify(taskRepository, never()).settleGuestClientReview(any(), any(), any());
        verify(taskStatusRecorder, never()).changed(any());
        verify(staffNotifier, never()).send(any());
    }

    // ================================================================================ AC31: the timer fires

    /**
     * AC31: 30 minutes after the client's last comment the task reopens exactly as a client "Request changes" would —
     * A5 → A6 with the deadline kept (R3'), {@code clientReview = CHANGES}, one history row (CLIENT_SILENCE, T2, the last
     * comment's cut and version, Vietnam times) and ONE notice each for editor and manager.
     */
    @Test
    void ac31_aQuietWindowReopensTheTaskOnceAsIfTheClientHadRequestedChanges() {
        assertTrue(service.reopen(due));

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A6, DEADLINE, false, null, 7);
        verify(taskRepository).settleGuestClientReview(TASK, "CHANGES", TaskStatusCatalog.TERMINAL);
        TaskStatusChange row = changedRow();
        assertEquals(TaskStatusCatalog.REVIEW_A5, row.from());
        assertEquals(TaskStatusCatalog.REVIEW_A6, row.to());
        assertEquals(TaskStatusHistory.Trigger.CLIENT_SILENCE, row.trigger());
        assertEquals(TaskStatusHistory.SwitchCode.T2, row.switchCode());
        assertEquals(TaskStatusHistory.ActorType.SYSTEM, row.actorType());
        assertEquals(ASSET, row.assetId());
        assertEquals(VERSION, row.versionId());
        assertEquals(3, row.versionNumber());
        assertEquals("Auto: reopened after new feedback (last client comment 14:05, fired 14:35)", row.reason());

        List<ReviewStaffNotifier.Notice> notices = notices();
        assertEquals(List.of(EDITOR, MANAGER), notices.stream().map(ReviewStaffNotifier.Notice::userId).toList(),
                "editor + manager, once each");
        ReviewStaffNotifier.Notice notice = notices.get(0);
        assertEquals(ClientFeedbackReopenServiceImpl.TITLE, notice.title());
        assertEquals(NotificationType.VIDEO_CHANGES_REQUESTED, notice.type());
        assertNull(notice.actorId(), "the actor is the client, not a user");
        assertFalse(notice.email(), "§11: app (+ web-push) for staff; the client's email is a later wave");
        // 11-G4: Vietnam time, English format; W5-A: English text, the status by its UI label.
        assertTrue(notice.body().contains("v3") && notice.body().contains("04 Oct 2026, 14:05")
                && notice.body().contains("04 Oct 2026, 14:35") && notice.body().contains("Client requested changes"),
                notice.body());
    }

    /**
     * VX-E18 (W5-A): the notices carry the agency's "client feedback received" row — the ONE staff-notice path drops them
     * when the agency switched it off (StaffNotifierImplTest); the task reopens either way.
     */
    @Test
    void theNoticesCarryTheAgencyRowSoTheMatrixCanSilenceThemButNotTheMove() {
        assertTrue(service.reopen(due));

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A6, DEADLINE, false, null, 7);
        assertTrue(notices().stream().allMatch(n -> n.matrixEvent() == AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED
                && "profile-1".equals(n.profileId())));
    }

    /**
     * W5-A / AC31 (client side): ONE ClientDecisionEvent per reopen, CLIENT_SILENCE, naming every client whose comments made
     * up the window, keyed by the comment that set the timer — so W5-D sends each of them one message for the window.
     */
    @Test
    void theReopenIsPublishedOnceWithEveryClientOfTheWindow() {
        when(windows.commenters(TASK, LAST_COMMENT, LocalDateTime.ofInstant(NOW, ZoneOffset.UTC))).thenReturn(List.of(
                new ClientFeedbackWindows.Commenter("guest-1", "Mai", "mai@client.test"),
                new ClientFeedbackWindows.Commenter("guest-2", "Huy", "huy@client.test")));

        assertTrue(service.reopen(due));

        ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(published.capture());
        xyz.hustlytasker.review.event.ClientDecisionEvent event =
                (xyz.hustlytasker.review.event.ClientDecisionEvent) published.getValue();
        assertEquals(xyz.hustlytasker.review.event.ClientDecisionEvent.Source.CLIENT_SILENCE, event.source());
        assertEquals(xyz.hustlytasker.review.event.ClientDecisionEvent.Decision.CHANGES_REQUESTED, event.decision());
        assertEquals(List.of("guest-1", "guest-2"),
                event.clients().stream().map(xyz.hustlytasker.review.event.ClientDecisionEvent.Client::guestSessionId).toList());
        assertEquals(COMMENT, event.eventKey());
        assertEquals(TASK, event.taskId());
        assertEquals(3, event.versionNumber());
        assertEquals(TaskStatusCatalog.REVIEW_A5, event.taskStatusBefore());
        assertEquals(TaskStatusCatalog.REVIEW_A6, event.taskStatusAfter());
        assertEquals(NOW, event.decidedAt());
    }

    /** 11-G3: the client-message event failing to publish never undoes the reopen, nor the staff notices. */
    @Test
    void aFailingPublishDoesNotUndoTheReopen() {
        org.mockito.Mockito.doThrow(new IllegalStateException("registry down")).when(eventPublisher).publishEvent(any());

        assertTrue(service.reopen(due));

        verify(taskRepository).settleGuestClientReview(TASK, "CHANGES", TaskStatusCatalog.TERMINAL);
        assertEquals(2, notices().size());
    }

    /** §7.2 T2 step 2: a client comment newer than the job's read restarted the 30 minutes — not due, nothing written. */
    @Test
    void aNewerClientCommentRestartsTheThirtyMinutes() {
        when(windows.open(eq(TASK), any())).thenReturn(Optional.of(
                new Window(TASK, WS, "comment-10", LocalDateTime.of(2026, 10, 4, 7, 20), ASSET, VERSION)));

        assertFalse(service.reopen(due));

        assertNothingMoved();
        verify(taskStatusRecorder, never()).skipped(any(), any());
    }

    // ================================================================================ R12: switches at fire time

    /** AC52 / R12: T2 was switched off after the job read the window — the timer is cancelled, the history says so. */
    @Test
    void ac52_switchingT2OffCancelsAPendingWindow() {
        when(automationSwitches.of(WS)).thenReturn(switches(false, true));

        assertFalse(service.reopen(due));

        assertNothingMoved();
        TaskStatusChange row = skippedRow(SkipReason.SWITCH_OFF);
        assertEquals(TaskStatusHistory.SwitchCode.T2, row.switchCode());
        assertEquals(COMMENT, row.eventKey(), "R8: one row per window");
        assertTrue(row.reason().startsWith("Auto: reopen after new feedback cancelled"), row.reason());
    }

    /** AC34: T2 stored on but C2 off — T2 is inert (it needs C2). */
    @Test
    void ac34_t2DoesNothingWhileC2IsOff() {
        when(automationSwitches.of(WS)).thenReturn(switches(true, false));

        assertFalse(service.reopen(due));

        assertNothingMoved();
        skippedRow(SkipReason.SWITCH_OFF);
    }

    // ================================================================================ §15 races / cancellations

    /** AC32 + §15: the client pressed Request changes first (V5 → A6) — the timer is skipped quietly, with one row. */
    @Test
    void ac32_aClientRequestChangesThatWonLeavesTheTimerOneSkipRow() {
        task(TaskStatusCatalog.REVIEW_A6, "CHANGES");
        when(windows.open(eq(TASK), any())).thenReturn(Optional.empty());

        assertFalse(service.reopen(due));

        assertNothingMoved();
        TaskStatusChange row = skippedRow(SkipReason.ALREADY_IN_STATE);
        assertEquals(TaskStatusCatalog.REVIEW_A6, row.from());
        assertEquals(TaskStatusHistory.Trigger.CLIENT_SILENCE, row.trigger());
        assertEquals(COMMENT, row.eventKey());
    }

    /** AC33: the client approved (task still A5, V8) — the window is closed; the timer never moves the task. */
    @Test
    void ac33_aClientApprovalCancelsTheTimerAndTheTaskStaysA5() {
        task(TaskStatusCatalog.REVIEW_A5, "APPROVED");
        when(windows.open(eq(TASK), any())).thenReturn(Optional.empty());

        assertFalse(service.reopen(due));

        assertNothingMoved();
        assertEquals(TaskStatusCatalog.REVIEW_A5, skippedRow(SkipReason.OTHER).from());
    }

    /** §7.2 T2 step 7 / R1: a task closed meanwhile is never reopened by the timer. */
    @Test
    void aClosedTaskIsNeverReopened() {
        task(TaskStatusCatalog.CANCELLED, "AWAITING");
        when(windows.open(eq(TASK), any())).thenReturn(Optional.empty());

        assertFalse(service.reopen(due));

        assertNothingMoved();
        skippedRow(SkipReason.TASK_CLOSED);
    }

    /** The task left A5 for another reason (V7 new cut → A2, a manager's move): not a valid predecessor any more. */
    @Test
    void aTaskThatLeftTheClientRoundIsLeftAlone() {
        task(TaskStatusCatalog.REVIEW_A2, null);
        when(windows.open(eq(TASK), any())).thenReturn(Optional.empty());

        assertFalse(service.reopen(due));

        assertNothingMoved();
        skippedRow(SkipReason.NOT_A_VALID_PREDECESSOR);
    }

    /** R7: the CAS lost to the client's click — the re-read finds A6, one skip row, no second move, no notice. */
    @Test
    void aLostCasToTheClientsClickIsSkippedQuietly() {
        when(taskRepository.casUpdateStatus(eq(TASK), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(0);
        when(taskRepository.findByIdAndWorkspaceId(TASK, WS)).thenReturn(Optional.of(task))
                .thenAnswer(inv -> {
                    task(TaskStatusCatalog.REVIEW_A6, "CHANGES");
                    return Optional.of(task);
                });

        assertFalse(service.reopen(due));

        verify(taskRepository, times(1)).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        verify(taskStatusRecorder, never()).changed(any());
        verify(staffNotifier, never()).send(any());
        skippedRow(SkipReason.ALREADY_IN_STATE);
    }

    /** R7: a concurrent edit that left the task at A5 (a title change) is retried; three losses are recorded. */
    @Test
    void threeLostCasInARowAreRecordedAsALostLock() {
        when(taskRepository.casUpdateStatus(eq(TASK), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(0);

        assertFalse(service.reopen(due));

        verify(taskRepository, times(3)).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        skippedRow(SkipReason.LOST_OPTIMISTIC_LOCK);
        verify(staffNotifier, never()).send(any());
    }

    @Test
    void aTaskGoneMeanwhileDoesNothing() {
        when(taskRepository.findByIdAndWorkspaceId(TASK, WS)).thenReturn(Optional.empty());

        assertFalse(service.reopen(due));

        assertNothingMoved();
        verify(taskStatusRecorder, never()).skipped(any(), any());
    }

    // ================================================================================ the job's list

    @Test
    void dueWindowsAreThoseQuietForThirtyMinutes() {
        LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
        when(windows.due(now, now.minusMinutes(30), 200)).thenReturn(List.of(due));

        assertEquals(List.of(due), service.dueWindows(200));
    }

    // ================================================================================ §12: the client's page

    /** §7.2 T2 step 4: the reopen time is the last comment + 30 minutes, as an instant (UTC). */
    @Test
    void reopensAtIsTheLastCommentPlusThirtyMinutes() {
        when(windows.open(anyCollection(), any())).thenReturn(Map.of(TASK, due));

        Map<String, Instant> at = service.reopensAt(List.of(TASK, "task-without-window"));

        assertEquals(Map.of(TASK, Instant.parse("2026-10-04T07:35:00Z")), at);
        assertEquals(ClientFeedbackReopenService.REOPEN_DELAY, java.time.Duration.ofMinutes(30));
    }

    @Test
    void reopensAtIsEmptyWithoutAWindowOrTasks() {
        when(windows.open(anyCollection(), any())).thenReturn(Map.of());

        assertTrue(service.reopensAt(List.of(TASK)).isEmpty());
        assertTrue(service.reopensAt(List.of()).isEmpty());
    }

    @Test
    void reopensAtForAGuestCommentFollowsItsCutToTheTask() {
        when(assetRepository.findById(ASSET)).thenReturn(Optional.of(
                ReviewAsset.builder().id(ASSET).workspaceId(WS).taskId(TASK).build()));
        when(windows.open(anyCollection(), any())).thenReturn(Map.of(TASK, due));
        when(shareLinkRepository.findBySlug("client-slug")).thenReturn(Optional.of(
                ShareLink.builder().slug("client-slug").taskId(TASK).name("CLIENT_BOARD").build()));

        assertEquals(Instant.parse("2026-10-04T07:35:00Z"), service.reopensAtForGuestComment("client-slug", VERSION));
        assertNull(service.reopensAtForGuestComment("client-slug", "unknown-version"));
        assertNull(service.reopensAtForGuestComment("client-slug", null));
        assertNull(service.reopensAtForGuestComment("unknown-slug", VERSION));
    }

    /**
     * §7.2 T2 step 6 (W3 fix): a guest of a staff-made link (no task — a director, a subcontractor) is not the client: no
     * promise that their notes reopen the task. Nor is the client link of ANOTHER task the window's.
     */
    @Test
    void reopensAtIsNeverPromisedThroughALinkThatIsNotTheTasksClientLink() {
        when(assetRepository.findById(ASSET)).thenReturn(Optional.of(
                ReviewAsset.builder().id(ASSET).workspaceId(WS).taskId(TASK).build()));
        when(windows.open(anyCollection(), any())).thenReturn(Map.of(TASK, due));
        when(shareLinkRepository.findBySlug("staff-slug")).thenReturn(Optional.of(
                ShareLink.builder().slug("staff-slug").name("for the director").build()));
        when(shareLinkRepository.findBySlug("other-task")).thenReturn(Optional.of(
                ShareLink.builder().slug("other-task").taskId("task-2").name("CLIENT_BOARD").build()));

        assertNull(service.reopensAtForGuestComment("staff-slug", VERSION));
        assertNull(service.reopensAtForGuestComment("other-task", VERSION));
    }
}
