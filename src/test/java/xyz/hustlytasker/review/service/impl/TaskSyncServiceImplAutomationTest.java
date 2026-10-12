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
import org.springframework.context.ApplicationEventPublisher;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.event.ReviewFixConfirmedEvent;
import xyz.hustlytasker.review.repository.GuestSessionRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.util.ClientLinkRevoker;
import xyz.hustlytasker.review.util.ReviewStaffNotifier;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SwitchCode;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Status automation v2 W1 — the decision tables of {@link TaskSyncServiceImpl} without Docker: §9.1 (a cut is ready:
 * V7, V1, E1, E1b, C1 off, R1, AC18, R8) and §9.3 (the client asks for changes: V5, AC11, AC12, AC17, C2 off). The real
 * database paths (CAS, history rows, the after-commit notices) are pinned by ReviewTaskSyncOnReadyIntegrationTest and
 * GuestDecisionIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskSyncServiceImplAutomationTest {

    private static final String WS = "ws-1";
    private static final String TASK = "task-1";
    private static final String ASSET = "asset-1";
    private static final String VERSION = "version-2";
    private static final String EDITOR = "editor-1";
    private static final String MANAGER = "manager-1";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 10, 10, 18, 0);

    @Mock private ReviewAssetRepository assetRepository;
    @Mock private ReviewVersionRepository reviewVersionRepository;
    @Mock private ClientLinkRevoker clientLinkRevoker;
    @Mock private GuestSessionRepository guestSessionRepository;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private TaskRepository taskRepository;
    @Mock private TaskStatusRecorder taskStatusRecorder;
    @Mock private TaskStatusHistoryRepository taskStatusHistoryRepository;
    @Mock private AutomationSwitches automationSwitches;
    @Mock private TaskManagerResolver taskManagerResolver;
    @Mock private ReviewStaffNotifier staffNotifier;
    @Mock private AgencyNotificationDefaults agencyNotificationDefaults;
    @Mock private UserRepository userRepository;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private Clock clock;

    @InjectMocks
    private TaskSyncServiceImpl service;

    private Task task;

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(Instant.parse("2026-10-03T08:00:00Z"));
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(assetRepository.findById(ASSET)).thenReturn(Optional.of(
                ReviewAsset.builder().id(ASSET).workspaceId(WS).taskId(TASK).build()));
        when(reviewVersionRepository.findById(VERSION)).thenReturn(Optional.of(
                ReviewVersion.builder().id(VERSION).assetId(ASSET).versionNumber(2).build()));
        when(taskRepository.findByIdAndWorkspaceId(TASK, WS)).thenAnswer(inv -> Optional.of(task));
        when(taskRepository.findById(TASK)).thenAnswer(inv -> Optional.of(task));
        when(taskRepository.casUpdateStatus(eq(TASK), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
        when(taskRepository.revokeClientExposure(eq(TASK), eq(WS), any())).thenReturn(1);
        when(taskStatusRecorder.skipped(any(), any())).thenReturn(true);
        when(automationSwitches.of(WS)).thenReturn(switches(true, true, false));
        when(automationSwitches.c2(WS)).thenAnswer(inv -> automationSwitches.of(WS).c2());
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of(MANAGER, EDITOR));
        when(agencyNotificationDefaults.allows(any(), any(), any())).thenReturn(true);
        when(userRepository.findById(EDITOR)).thenReturn(Optional.of(
                User.builder().id(EDITOR).username("lan").displayName("Lan").build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(anyString(), anyString())).thenReturn(Optional.empty());
    }

    private static AutomationSwitches.Switches switches(boolean c1, boolean c2, boolean t3) {
        AutomationSwitches.Switches d = AutomationSwitches.Switches.defaults(WS);
        return new AutomationSwitches.Switches(WS, c1, c2, true, false, false, null, t3, false, d.idleReminders());
    }

    private Task task(String status, String clientReview) {
        task = Task.builder().id(TASK).workspaceId(WS).title("Promo").status(status).assigneeId(EDITOR)
                .assignedById(MANAGER).deadline(DEADLINE).clientReview(clientReview).version(7).isArchived(false)
                .profileId("profile-1").build();
        return task;
    }

    private void ready() {
        service.syncTaskOnVersionReady(WS, ASSET, VERSION, EDITOR);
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
        verify(staffNotifier, atLeastOnce()).send(sent.capture());
        return sent.getAllValues().stream().flatMap(Collection::stream).toList();
    }

    // ================================================================================ §9.1 C1 table

    /** AC1 / V1: Đang thực hiện → A2, deadline kept, one C1 row with the version, managers (not the uploader) + email. */
    @Test
    void ac1_aReadyCutMovesAnInProgressTaskToInternalReview() {
        task(TaskStatusCatalog.IN_PROGRESS, null);

        ready();

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, null, 7);
        TaskStatusChange row = changedRow();
        assertEquals(TaskStatusCatalog.IN_PROGRESS, row.from());
        assertEquals(TaskStatusCatalog.REVIEW_A2, row.to());
        assertEquals(SwitchCode.C1, row.switchCode());
        assertEquals(TaskStatusHistory.Trigger.VIDEO_READY, row.trigger());
        assertEquals(TaskStatusHistory.ActorType.SYSTEM, row.actorType());
        assertEquals(EDITOR, row.actorUserId());
        assertEquals(VERSION, row.versionId());
        assertEquals(2, row.versionNumber());
        List<ReviewStaffNotifier.Notice> notices = notices();
        assertEquals(1, notices.size(), "the uploader is never told by this path — they get 'vN ready'");
        assertEquals(MANAGER, notices.get(0).userId());
        assertEquals(TaskSyncServiceImpl.TITLE_V1, notices.get(0).title());
        assertTrue(notices.get(0).email());
        // 11-1 (W5-A): "Task moved to Submitted for review", the task to open, the uploader named as the actor (11-G1), and
        // the agency's "Internal review requested" row deciding App and email.
        assertEquals("Task moved to Submitted for review", notices.get(0).title());
        assertEquals(TASK, notices.get(0).taskId());
        assertEquals(EDITOR, notices.get(0).actorId());
        assertEquals(xyz.hustlytasker.notification.service.AgencyNotificationEvent.INTERNAL_REVIEW_REQUESTED,
                notices.get(0).matrixEvent());
        // R5: every new head asks for its live links to die — none here, so no revoke notice and no client-mark write.
        verify(clientLinkRevoker).revoke(WS, ASSET, task);
        verify(taskRepository, never()).revokeClientExposure(any(), any(), any());
    }

    /** AC3 / E1: Nhận task → Quá hạn + "nộp mà chưa Bắt đầu", not A2. */
    @Test
    void ac3_aCutReadyBeforeStartPutsTheTaskOverdueAndTellsTheManager() {
        task(TaskStatusCatalog.ASSIGNED, null);
        // E1 is not subject to the agency defaults (mandatory notice).
        when(agencyNotificationDefaults.allows(any(), any(), any())).thenReturn(false);

        ready();

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.OVERDUE, DEADLINE, false, null, 7);
        TaskStatusChange row = changedRow();
        assertEquals(TaskStatusCatalog.OVERDUE, row.to());
        assertEquals(TaskSyncServiceImpl.REASON_E1, row.reason());
        ReviewStaffNotifier.Notice notice = notices().get(0);
        assertEquals(TaskSyncServiceImpl.TITLE_E1, notice.title());
        // 11-3 (English, owner 2026-10-04) — with §9.2's pay consequence, App + email, the task to open.
        assertTrue(notice.body().startsWith("Lan submitted v2 of \"Promo\" without pressing Start. The task moved to Overdue"),
                notice.body());
        assertTrue(notice.body().contains("not counted in the editor's pending pay until you move the task"), notice.body());
        assertTrue(notice.email());
        assertEquals(TASK, notice.taskId());
        assertEquals(xyz.hustlytasker.notification.service.AgencyNotificationEvent.SUBMITTED_WITHOUT_START, notice.matrixEvent());
    }

    /** AC4 / E1b: Quá hạn stays, managers told — once: a replay finds its skip row already written. */
    @Test
    void ac4_aCutReadyWhileOverdueKeepsItAndTellsTheManagerOnce() {
        task(TaskStatusCatalog.OVERDUE, null);

        ready();

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        TaskStatusChange row = skippedRow(SkipReason.ALREADY_IN_STATE);
        assertEquals(TaskStatusCatalog.OVERDUE, row.to());
        assertEquals(SwitchCode.C1, row.switchCode());
        assertEquals(VERSION, row.eventKey());
        ReviewStaffNotifier.Notice notice = notices().get(0);
        assertEquals(TaskSyncServiceImpl.TITLE_E1B, notice.title());
        assertTrue(notice.body().startsWith("Lan submitted v2 of \"Promo\" while the task is Overdue"), notice.body());
        assertTrue(notice.body().contains("not counted in the editor's pending pay"), notice.body());
        assertTrue(notice.email(), "11-3: App + email");
    }

    @Test
    void ac4_aReplayedReadyOnAnOverdueTaskTellsNobody() {
        task(TaskStatusCatalog.OVERDUE, null);
        when(taskStatusRecorder.skipped(any(), any())).thenReturn(false); // R8: the row of this READY already exists

        ready();

        verify(staffNotifier, never()).send(org.mockito.ArgumentMatchers.argThat(n -> !n.isEmpty()));
    }

    /** §7.4 C1 off: no move (skip SWITCH_OFF), no manager notice. */
    @Test
    void c1Off_aReadyCutLeavesTheStatusAndRecordsWhy() {
        task(TaskStatusCatalog.IN_PROGRESS, null);
        when(automationSwitches.of(WS)).thenReturn(switches(false, true, false));

        ready();

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        TaskStatusChange row = skippedRow(SkipReason.SWITCH_OFF);
        assertEquals(TaskStatusCatalog.REVIEW_A2, row.to());
        assertEquals(SwitchCode.C1, row.switchCode());
        verify(staffNotifier, never()).send(org.mockito.ArgumentMatchers.argThat(n -> !n.isEmpty()));
    }

    /** A2 stays; the history says so (once per READY). */
    @Test
    void aReadyCutOnAnA2TaskRecordsAlreadyInState() {
        task(TaskStatusCatalog.REVIEW_A2, null);

        ready();

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        assertEquals(TaskStatusCatalog.REVIEW_A2, skippedRow(SkipReason.ALREADY_IN_STATE).to());
    }

    /** R1: a Hoàn tất task never moves; a live link on it still dies (R5) and the mark is left alone. */
    @Test
    void r1_aCompletedTaskIsNeverMovedButItsLiveLinkIsRevoked() {
        task(TaskStatusCatalog.COMPLETED, "APPROVED");
        when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(1);
        // 11-12: the link that died was the task's client link (it held the cut) — not a staff share.
        when(clientLinkRevoker.revokedClientLinkHeld(WS, TASK, ASSET)).thenReturn(true);

        ready();

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        verify(taskRepository, never()).revokeClientExposure(any(), any(), any());
        assertEquals(SwitchCode.C1, skippedRow(SkipReason.TASK_CLOSED).switchCode());
        ReviewStaffNotifier.Notice notice = notices().get(0);
        assertEquals(TaskSyncServiceImpl.TITLE_LINK_REVOKED, notice.title());
        // 11-12 (W5 review fix): a closed task stays closed (R1) — no "Approve & send" advice for it.
        assertTrue(notice.body().endsWith("The task stays Completed."), notice.body());
        assertFalse(notice.body().contains("Approve & send"), notice.body());
    }

    /** AC2 / R8: this version's READY already moved the task — a replay does nothing at all. */
    @Test
    void ac2_aReplayedReadyThatAlreadyMovedTheTaskDoesNothing() {
        task(TaskStatusCatalog.REVIEW_A2, null);
        when(taskStatusHistoryRepository.existsByTaskIdAndVersionIdAndTriggerAndOutcome(
                TASK, VERSION, TaskStatusHistory.Trigger.VIDEO_READY, TaskStatusHistory.Outcome.CHANGED)).thenReturn(true);

        ready();

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        verify(taskStatusRecorder, never()).skipped(any(), any());
        verify(taskStatusRecorder, never()).changed(any());
        verify(staffNotifier, never()).send(org.mockito.ArgumentMatchers.argThat(n -> !n.isEmpty()));
    }

    /** AC18: binned between READY and the listener — one VERSION_TRASHED row under its own key, nothing else. */
    @Test
    void ac18_aCutBinnedBeforeTheListenerRanLeavesEverythingAlone() {
        task(TaskStatusCatalog.REVIEW_A5, "AWAITING");
        when(assetRepository.findById(ASSET)).thenReturn(Optional.of(ReviewAsset.builder().id(ASSET).workspaceId(WS)
                .taskId(TASK).deletedAt(LocalDateTime.of(2026, 10, 3, 7, 0)).build()));

        ready();

        TaskStatusChange row = skippedRow(SkipReason.VERSION_TRASHED);
        assertEquals("trashed:" + VERSION, row.eventKey());
        verify(clientLinkRevoker, never()).revoke(any(), any(), any());
        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        verify(staffNotifier, never()).send(any());
    }

    // ================================================================================ §9.1 step 4 — V7

    /** AC13 + decision 2026-10-03: an A5 the client already approved is revoked too, back to A2, whatever C1 says. */
    @Test
    void ac13_aNewCutOnAnApprovedA5RevokesTheLinkAndPullsItBackEvenWithC1Off() {
        task(TaskStatusCatalog.REVIEW_A5, "APPROVED");
        when(automationSwitches.of(WS)).thenReturn(switches(false, true, false));
        when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(1);
        when(agencyNotificationDefaults.allows(any(), any(), any())).thenReturn(false); // revoke notice is mandatory

        ready();

        verify(taskRepository).revokeClientExposure(eq(TASK), eq(WS),
                org.mockito.ArgumentMatchers.argThat(set -> set.contains("APPROVED") && set.contains("AWAITING")
                        && set.contains("CHANGES")));
        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, null, 7);
        TaskStatusChange row = changedRow();
        assertEquals(SwitchCode.ALWAYS_ON, row.switchCode());
        assertEquals(TaskSyncServiceImpl.REASON_V7, row.reason());
        ReviewStaffNotifier.Notice notice = notices().get(0);
        assertEquals(MANAGER, notice.userId());
        assertEquals(TaskSyncServiceImpl.TITLE_LINK_REVOKED, notice.title());
        assertTrue(notice.body().contains("The task moved to Submitted for review."), notice.body());
        assertTrue(notice.email());
        // 11-12: never switchable — the locked matrix row.
        assertEquals(xyz.hustlytasker.notification.service.AgencyNotificationEvent.CLIENT_LINK_REVOKED, notice.matrixEvent());
        verify(taskStatusRecorder, never()).skipped(any(), eq(SkipReason.SWITCH_OFF));
    }

    /** Decision 2026-10-03: A6 + T3 on + the task's editor uploaded → A7, as "Confirm fix done" would; one notice. */
    @Test
    void ac37_aRevisedCutInTheClientRoundWithT3GoesToA7AndStillRevokesTheLink() {
        task(TaskStatusCatalog.REVIEW_A6, "CHANGES");
        when(automationSwitches.of(WS)).thenReturn(switches(true, true, true));
        when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(1);

        ready();

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A7, DEADLINE, false, null, 7);
        TaskStatusChange t3 = changedRow();
        assertEquals(SwitchCode.T3, t3.switchCode());
        assertEquals(TaskStatusCatalog.REVIEW_A7, t3.to());
        TaskStatusChange v7 = skippedRow(SkipReason.OTHER);
        assertEquals(SwitchCode.ALWAYS_ON, v7.switchCode());
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, atLeastOnce()).publishEvent(events.capture());
        ReviewFixConfirmedEvent fix = events.getAllValues().stream().filter(ReviewFixConfirmedEvent.class::isInstance)
                .map(ReviewFixConfirmedEvent.class::cast).findFirst().orElseThrow();
        assertFalse(fix.notifyManagers(), "the managers get the revoke notice instead — one notice per person");
        List<ReviewStaffNotifier.Notice> notices = notices();
        assertEquals(1, notices.size());
        assertTrue(notices.get(0).body().contains("The task moved to Client feedback fixed."), notices.get(0).body());
    }

    /** A6 with T3 off: the link is revoked and the task goes back to A2; T3's skip is on the record. */
    @Test
    void aRevisedCutInTheClientRoundWithT3OffGoesBackToA2() {
        task(TaskStatusCatalog.REVIEW_A6, "CHANGES");

        ready();

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, null, 7);
        assertEquals(SwitchCode.ALWAYS_ON, changedRow().switchCode());
        assertEquals(SwitchCode.T3, skippedRow(SkipReason.SWITCH_OFF).switchCode());
    }

    /** A5 that was never sent (no mark, no live link): not V7 — an ordinary V1 move under C1. */
    @Test
    void anA5WithoutALiveLinkIsAnOrdinaryV1Move() {
        task(TaskStatusCatalog.REVIEW_A5, null);
        when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(0);

        ready();

        TaskStatusChange row = changedRow();
        assertEquals(SwitchCode.C1, row.switchCode());
        assertEquals(TaskStatusCatalog.REVIEW_A2, row.to());
        assertEquals(TaskSyncServiceImpl.TITLE_V1, notices().get(0).title());
    }

    /**
     * R5 (W1 fix): the head's own transaction already revoked the links (the event's count). The listener's own revoke
     * finds nothing, yet "was there a live link" and the managers' notice still see the one that died.
     */
    @Test
    void ac13_linksRevokedWithTheHeadStillCountForTheMoveAndTheNotice() {
        task(TaskStatusCatalog.REVIEW_A5, "AWAITING");
        when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(0);

        service.syncTaskOnVersionReady(WS, ASSET, VERSION, EDITOR, true, 1);

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, null, 7);
        assertEquals(SwitchCode.ALWAYS_ON, changedRow().switchCode());
        assertEquals(TaskSyncServiceImpl.TITLE_LINK_REVOKED, notices().get(0).title());
    }

    /** V7 moved the task (it was marked sent) but no link was left to kill: the notice says the move, not a revoke. */
    @Test
    void ac13_aV7MoveWithNoLiveLinkLeftDoesNotClaimALinkWasRevoked() {
        task(TaskStatusCatalog.REVIEW_A5, "AWAITING");
        when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(0);

        ready();

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, null, 7);
        ReviewStaffNotifier.Notice notice = notices().get(0);
        assertEquals(TaskSyncServiceImpl.TITLE_V7_MOVED + "Submitted for review", notice.title());
        assertFalse(notice.body().contains("revoked"), notice.body());
    }

    /**
     * R5 (W1 fix): outside the client round a live link holding the cut (a staff link) dies too; C1 still moves. 11-12
     * (W5 review fix — this test asserted the revoke notice before): that link was never the CLIENT's, so the managers get
     * the ordinary V1 notice, not the locked "Client link revoked" one.
     */
    @Test
    void r5_aStaffLinkOutsideTheClientRoundIsRevokedAndTheManagersHearTheV1Move() {
        task(TaskStatusCatalog.IN_PROGRESS, null);
        when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(1);

        ready();

        verify(taskRepository, never()).revokeClientExposure(any(), any(), any());
        TaskStatusChange row = changedRow();
        assertEquals(SwitchCode.C1, row.switchCode());
        assertEquals(TaskStatusCatalog.REVIEW_A2, row.to());
        List<ReviewStaffNotifier.Notice> notices = notices();
        assertEquals(1, notices.size(), "one notice per person (§11)");
        assertEquals(TaskSyncServiceImpl.TITLE_V1, notices.get(0).title());
        assertEquals(xyz.hustlytasker.notification.service.AgencyNotificationEvent.INTERNAL_REVIEW_REQUESTED,
                notices.get(0).matrixEvent());
        verify(clientLinkRevoker).revokedClientLinkHeld(WS, TASK, ASSET);
    }

    /** 11-12: a client link copied before the task was sent (legacy CLIENT_BOARD) that held the cut is the client's. */
    @Test
    void aClientLinkCopiedBeforeSendingThatDiesIsStillTheClientLinkNotice() {
        task(TaskStatusCatalog.IN_PROGRESS, null);
        when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(1);
        when(clientLinkRevoker.revokedClientLinkHeld(WS, TASK, ASSET)).thenReturn(true);

        ready();

        ReviewStaffNotifier.Notice notice = notices().get(0);
        assertEquals(TaskSyncServiceImpl.TITLE_LINK_REVOKED, notice.title());
        assertTrue(notice.body().contains("The task moved to Submitted for review. Review it again, then Approve & send."),
                notice.body());
    }

    /**
     * 11-12 (W5 review fix): a staff share holding the cut on an internal-round task (A2 / A3, never sent) is revoked
     * (R5), but nobody is told "Client link revoked" — at A2 the READY moves nothing (already there) and at A3 it waits for
     * Confirm fix done (T3 off), so there is no notice at all.
     */
    @Test
    void aStaffShareOnAnInternalRoundTaskIsRevokedWithoutTheClientLinkNotice() {
        for (String status : List.of(TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A3)) {
            org.mockito.Mockito.clearInvocations(staffNotifier, taskRepository, taskStatusRecorder);
            task(status, null);
            when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(1);

            ready();

            verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
            verify(taskRepository, never()).revokeClientExposure(any(), any(), any());
            verify(staffNotifier, never()).send(org.mockito.ArgumentMatchers.argThat(n -> !n.isEmpty()));
        }
    }

    /** §9.2 (W1 fix): a head moved by an admin's restore is not the editor's submission — no E1 on a Nhận task. */
    @Test
    void aRestoredHeadNeverRunsE1() {
        task(TaskStatusCatalog.ASSIGNED, null);

        service.syncTaskOnVersionReady(WS, ASSET, VERSION, EDITOR, false, 0);

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        TaskStatusChange row = skippedRow(SkipReason.OTHER);
        assertEquals(SwitchCode.C1, row.switchCode());
        assertEquals(TaskSyncServiceImpl.REASON_HEAD_CHANGED, row.reason());
        assertEquals(TaskStatusCatalog.ASSIGNED, row.to());
        verify(staffNotifier, never()).send(org.mockito.ArgumentMatchers.argThat(n -> !n.isEmpty()));
    }

    /** §9.2 (W1 fix): a restore in the client round still runs V7 — but T3 never sends it on to A7 for the uploader. */
    @Test
    void aRestoredHeadInTheClientRoundRunsV7ButNotT3() {
        task(TaskStatusCatalog.REVIEW_A6, "CHANGES");
        when(automationSwitches.of(WS)).thenReturn(switches(true, true, true));
        when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(1);

        service.syncTaskOnVersionReady(WS, ASSET, VERSION, EDITOR, false, 0);

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, null, 7);
        assertEquals(SwitchCode.ALWAYS_ON, changedRow().switchCode());
        verify(eventPublisher, never()).publishEvent(org.mockito.ArgumentMatchers.isA(ReviewFixConfirmedEvent.class));
        // 11-12 (W5-A): a restore is no submission — the notice says the newest version changed, not that a cut "came in".
        ReviewStaffNotifier.Notice notice = notices().get(0);
        assertEquals(TaskSyncServiceImpl.TITLE_LINK_REVOKED, notice.title());
        assertTrue(notice.body().startsWith("The newest version of \"Promo\" changed (now v2"), notice.body());
        assertFalse(notice.body().contains("came in"), notice.body());
    }

    /** A3 (internal fix round) with T3 off: stays, T3's skip recorded — the existing behaviour (AC7). */
    @Test
    void ac7_anInternalFixRoundWaitsForConfirmFixDoneWhenT3IsOff() {
        task(TaskStatusCatalog.REVIEW_A3, null);

        ready();

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        TaskStatusChange row = skippedRow(SkipReason.SWITCH_OFF);
        assertEquals(SwitchCode.T3, row.switchCode());
        assertEquals(TaskStatusCatalog.REVIEW_A4, row.to());
    }

    // ================================================================================ §9.3 — V5

    private void requestChanges() {
        when(guestSessionRepository.findById("guest-1")).thenReturn(Optional.of(
                GuestSession.builder().id("guest-1").name("Mai").email("mai@client.test").build()));
        service.syncTaskOnGuestChangesRequested(TASK, "guest-1", ASSET, VERSION, "decision-1");
    }

    /** AC10 / V5: A5 → A6 (C2), deadline kept, a CLIENT row named after the client, keyed by the decision. */
    @Test
    void ac10_requestChangesMovesA5ToA6() {
        task(TaskStatusCatalog.REVIEW_A5, "AWAITING");

        requestChanges();

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A6, DEADLINE, false, null, 7);
        TaskStatusChange row = changedRow();
        assertEquals(SwitchCode.C2, row.switchCode());
        assertEquals(TaskStatusHistory.ActorType.CLIENT, row.actorType());
        assertEquals("Mai", row.actorName());
        assertEquals("mai@client.test", row.actorEmail());
        assertEquals(ASSET, row.assetId());
        assertEquals(2, row.versionNumber());
        verify(taskRepository).settleGuestClientReview(TASK, "CHANGES", TaskStatusCatalog.TERMINAL);
    }

    /**
     * AC12: a status the manager set while the link was live (A2, still marked sent) → Revision, deadline kept. Was
     * {@code task(A2, null)}: §9.3 only accepts a task that was sent (W1 fix) — the unmarked case is the next test.
     */
    @Test
    void ac12_requestChangesFromAnotherOpenStatusFallsBackToRevisionKeepingTheDeadline() {
        task(TaskStatusCatalog.REVIEW_A2, "AWAITING");

        requestChanges();

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVISION, DEADLINE, false, null, 7);
        assertEquals(TaskStatusCatalog.REVISION, changedRow().to());
    }

    /** §9.3 (W1 fix): a task never sent (A2, no mark — a link copied by hand) is not moved and gets no client mark. */
    @Test
    void requestChangesOnATaskNeverSentMovesNothingAndMarksNothing() {
        task(TaskStatusCatalog.REVIEW_A2, null);

        requestChanges();

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        verify(taskRepository, never()).settleGuestClientReview(any(), any(), any());
        TaskStatusChange row = skippedRow(SkipReason.NOT_A_VALID_PREDECESSOR);
        assertEquals(TaskStatusCatalog.REVISION, row.to());
        assertEquals(TaskSyncServiceImpl.REASON_NOT_SENT, row.reason());
    }

    /** R4 (W1 fix, the portal's rule): a sent task with nobody on it is not pulled into Revision; the mark is kept. */
    @Test
    void requestChangesOnASentTaskWithNoEditorDoesNotMoveIt() {
        task(TaskStatusCatalog.REVIEW_A2, "AWAITING");
        task.setAssigneeId(null);

        requestChanges();

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        assertEquals(TaskStatusCatalog.REVISION, skippedRow(SkipReason.NOT_A_VALID_PREDECESSOR).to());
        verify(taskRepository).settleGuestClientReview(TASK, "CHANGES", TaskStatusCatalog.TERMINAL);
    }

    /** AC11: A6 stays (no move, never back); the skip says why; the client mark is still recorded. */
    @Test
    void ac11_requestChangesAgainOnA6KeepsIt() {
        task(TaskStatusCatalog.REVIEW_A6, "CHANGES");

        requestChanges();

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        TaskStatusChange row = skippedRow(SkipReason.ALREADY_IN_STATE);
        assertEquals("decision-1", row.eventKey());
        verify(taskRepository).settleGuestClientReview(TASK, "CHANGES", TaskStatusCatalog.TERMINAL);
    }

    /** §7.4 C2 off: the mark is recorded, the status is not moved. */
    @Test
    void c2Off_requestChangesRecordsTheMarkButLeavesTheStatus() {
        task(TaskStatusCatalog.REVIEW_A5, "AWAITING");
        when(automationSwitches.of(WS)).thenReturn(switches(true, false, false));

        requestChanges();

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        assertEquals(TaskStatusCatalog.REVIEW_A6, skippedRow(SkipReason.SWITCH_OFF).to());
        verify(taskRepository).settleGuestClientReview(TASK, "CHANGES", TaskStatusCatalog.TERMINAL);
    }

    /** AC17 / R1: Hoàn tất — status, pay and the client mark stay; the skip is recorded. */
    @Test
    void ac17_requestChangesOnACompletedTaskChangesNothing() {
        task(TaskStatusCatalog.COMPLETED, "APPROVED");

        requestChanges();

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        verify(taskRepository, never()).settleGuestClientReview(any(), any(), any());
        assertEquals(SwitchCode.C2, skippedRow(SkipReason.TASK_CLOSED).switchCode());
    }

    /** R7: the CAS lost — no move, a LOST_OPTIMISTIC_LOCK row for the backup listener to retry from. */
    @Test
    void requestChangesThatLosesTheCasRecordsTheSkip() {
        task(TaskStatusCatalog.REVIEW_A5, "AWAITING");
        when(taskRepository.casUpdateStatus(eq(TASK), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(0);

        requestChanges();

        verify(taskStatusRecorder, never()).changed(any());
        assertEquals(TaskStatusCatalog.REVIEW_A6, skippedRow(SkipReason.LOST_OPTIMISTIC_LOCK).to());
    }

    /**
     * V8 (§9.5): approving only records the mark — the status is never touched. §14 / W1-A 2e (W1 fix): the approval is
     * one SKIPPED row like the portal's — CLIENT_APPROVE, the client named, the cut, keyed by the decision.
     */
    @Test
    void v8_approveOnlyRecordsTheClientMarkAndOneHistoryRow() {
        task(TaskStatusCatalog.REVIEW_A5, "AWAITING");
        when(guestSessionRepository.findById("guest-1")).thenReturn(Optional.of(
                GuestSession.builder().id("guest-1").name("Mai").email("mai@client.test").build()));
        when(taskRepository.settleGuestClientReview(TASK, "APPROVED", TaskStatusCatalog.TERMINAL)).thenReturn(1);

        service.settleTaskOnGuestApproved(TASK, "guest-1", ASSET, VERSION, "decision-9");

        verify(taskRepository).settleGuestClientReview(TASK, "APPROVED", TaskStatusCatalog.TERMINAL);
        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        verify(taskStatusRecorder, never()).changed(any());
        TaskStatusChange row = skippedRow(SkipReason.ALREADY_IN_STATE);
        assertEquals(TaskStatusHistory.Trigger.CLIENT_APPROVE, row.trigger());
        assertEquals(null, row.switchCode());
        assertEquals(TaskStatusHistory.ActorType.CLIENT, row.actorType());
        assertEquals("Mai", row.actorName());
        assertEquals("mai@client.test", row.actorEmail());
        assertEquals(ASSET, row.assetId());
        assertEquals(VERSION, row.versionId());
        assertEquals(TaskStatusCatalog.REVIEW_A5, row.from());
        assertEquals(TaskStatusCatalog.REVIEW_A5, row.to());
        assertEquals("decision-9", row.eventKey());
    }

    /** R8: a replayed approval finds the mark already set — no second row (old events carry no decision key). */
    @Test
    void v8_aReplayedApprovalWritesNoSecondRow() {
        task(TaskStatusCatalog.REVIEW_A5, "APPROVED");
        when(taskRepository.settleGuestClientReview(TASK, "APPROVED", TaskStatusCatalog.TERMINAL)).thenReturn(0);

        service.settleTaskOnGuestApproved(TASK, "guest-1", ASSET, VERSION, null);

        verify(taskStatusRecorder, never()).skipped(any(), any());
    }
}
