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
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.event.ReviewFixConfirmedEvent;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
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
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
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
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §7.2 T3 / V3a (W3-B) without Docker — "Submit revised versions automatically" on a READY cut: what "Confirm fix
 * done" does, in both rounds (AC36 A3 → A4, AC37 A6 → A7 with V7's revoke), only for the task's editor or an admin (R11,
 * AC39), with the §7.2 item 7 history text; T3 off keeps AC7. The READY-only rule (AC38) is the caller's: this service is
 * reached from {@code ReviewVersionReadyEvent} only (pinned end to end by AutoSubmitRevisedVersionIntegrationTest).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskSyncServiceImplT3Test {

    private static final String WS = "ws-1";
    private static final String TASK = "task-1";
    private static final String ASSET = "asset-1";
    private static final String VERSION = "version-2";
    private static final String EDITOR = "editor-1";
    private static final String MANAGER = "manager-1";
    private static final String ADMIN = "admin-1";
    private static final String OTHER = "member-2";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 10, 10, 18, 0);

    @Mock private ReviewAssetRepository assetRepository;
    @Mock private ReviewVersionRepository reviewVersionRepository;
    @Mock private ReviewCommentRepository commentRepository;
    @Mock private ClientLinkRevoker clientLinkRevoker;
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
        when(clock.instant()).thenReturn(Instant.parse("2026-10-04T08:00:00Z"));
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
        when(automationSwitches.of(WS)).thenReturn(switches(true));
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of(MANAGER, EDITOR));
        when(agencyNotificationDefaults.allows(any(), any(), any())).thenReturn(true);
        when(userRepository.findById(EDITOR)).thenReturn(Optional.of(
                User.builder().id(EDITOR).username("lan").displayName("Lan").build()));
        when(userRepository.findById(ADMIN)).thenReturn(Optional.of(
                User.builder().id(ADMIN).username("minh").displayName("Minh").build()));
        when(userRepository.findById(OTHER)).thenReturn(Optional.of(
                User.builder().id(OTHER).username("khoa").build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(anyString(), anyString())).thenReturn(Optional.empty());
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(ADMIN, WS)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(ADMIN).workspaceId(WS).role(WorkspaceRole.ADMIN).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(OTHER, WS)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(OTHER).workspaceId(WS).role(WorkspaceRole.MEMBER).build()));
    }

    private static AutomationSwitches.Switches switches(boolean t3) {
        AutomationSwitches.Switches d = AutomationSwitches.Switches.defaults(WS);
        return new AutomationSwitches.Switches(WS, true, true, true, false, false, null, t3, false, d.idleReminders());
    }

    private void task(String status, String clientReview) {
        task = Task.builder().id(TASK).workspaceId(WS).title("Promo").status(status).assigneeId(EDITOR)
                .assignedById(MANAGER).deadline(DEADLINE).clientReview(clientReview).version(7).isArchived(false)
                .profileId("profile-1").build();
    }

    private void readyBy(String uploaderId) {
        service.syncTaskOnVersionReady(WS, ASSET, VERSION, uploaderId);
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

    private Optional<ReviewFixConfirmedEvent> fixEvent() {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, org.mockito.Mockito.atLeast(0)).publishEvent(events.capture());
        return events.getAllValues().stream().filter(ReviewFixConfirmedEvent.class::isInstance)
                .map(ReviewFixConfirmedEvent.class::cast).findFirst();
    }

    // ================================================================================ internal round (A3)

    /**
     * AC36: T3 on, the task's editor uploads the fix and it finishes processing — A3 → A4 (deadline kept), the row names
     * T3 and says "Auto: revised version submitted (v2 ready, uploaded by Lan)", and "Confirm fix done"'s side effects
     * follow (open notes resolved, managers told — the fix-confirmed event with notifyManagers).
     */
    @Test
    void ac36_aRevisedCutFromTheEditorSubmitsTheInternalRound() {
        task(TaskStatusCatalog.REVIEW_A3, null);

        readyBy(EDITOR);

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A4, DEADLINE, false, null, 7);
        TaskStatusChange row = changedRow();
        assertEquals(SwitchCode.T3, row.switchCode());
        assertEquals(TaskStatusHistory.Trigger.VIDEO_READY, row.trigger());
        assertEquals(TaskStatusCatalog.REVIEW_A3, row.from());
        assertEquals(TaskStatusCatalog.REVIEW_A4, row.to());
        assertEquals(EDITOR, row.actorUserId());
        assertEquals(VERSION, row.versionId());
        assertEquals("Auto: revised version submitted (v2 ready, uploaded by Lan)", row.reason());
        ReviewFixConfirmedEvent fix = fixEvent().orElseThrow();
        assertTrue(fix.notifyManagers());
        assertEquals(EDITOR, fix.actorUserId());
        assertEquals(ASSET, fix.assetId());
    }

    /** AC36 / R11: an admin who is not the task's editor may press "Confirm fix done" — so T3 acts for them too. */
    @Test
    void ac36_aRevisedCutFromAnAdminSubmitsToo() {
        task(TaskStatusCatalog.REVIEW_A3, null);

        readyBy(ADMIN);

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A4, DEADLINE, false, null, 7);
        assertEquals("Auto: revised version submitted (v2 ready, uploaded by Minh)", changedRow().reason());
    }

    /** AC39 / R11: the uploader is neither the task's editor nor an admin — no move, the skip says why. */
    @Test
    void ac39_anUploaderWhoCouldNotConfirmTheFixDoesNotSubmit() {
        task(TaskStatusCatalog.REVIEW_A3, null);

        readyBy(OTHER);

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        TaskStatusChange row = skippedRow(SkipReason.NOT_PERMITTED);
        assertEquals(SwitchCode.T3, row.switchCode());
        assertEquals(TaskStatusCatalog.REVIEW_A4, row.to());
        assertEquals("Auto: revised version not submitted (v2 ready, uploaded by khoa)", row.reason());
        assertTrue(fixEvent().isEmpty());
    }

    /** AC7: T3 off — the task waits at A3 for "Confirm fix done"; one SWITCH_OFF row. */
    @Test
    void ac7_t3OffLeavesTheInternalRoundWaiting() {
        task(TaskStatusCatalog.REVIEW_A3, null);
        when(automationSwitches.of(WS)).thenReturn(switches(false));

        readyBy(EDITOR);

        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
        TaskStatusChange row = skippedRow(SkipReason.SWITCH_OFF);
        assertEquals(SwitchCode.T3, row.switchCode());
        assertEquals("Auto: revised version not submitted (v2 ready, uploaded by Lan)", row.reason());
        assertTrue(fixEvent().isEmpty());
    }

    /** R7: the CAS lost — left for the editor, recorded as a lost lock (never as "submitted"). */
    @Test
    void aLostCasLeavesTheFixRoundForTheEditor() {
        task(TaskStatusCatalog.REVIEW_A3, null);
        when(taskRepository.casUpdateStatus(eq(TASK), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(0);

        readyBy(EDITOR);

        verify(taskStatusRecorder, never()).changed(any());
        assertTrue(skippedRow(SkipReason.LOST_OPTIMISTIC_LOCK).reason().startsWith("Auto: revised version not submitted"));
        assertTrue(fixEvent().isEmpty());
    }

    // ================================================================================ client round (A6)

    /** AC37 + decision 2026-10-03: A6 → A7 with V7's revoke; the T3 row carries the §7.2 item 7 text. */
    @Test
    void ac37_aRevisedCutInTheClientRoundGoesToA7WithTheT3Text() {
        task(TaskStatusCatalog.REVIEW_A6, "CHANGES");
        when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(1);

        readyBy(EDITOR);

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A7, DEADLINE, false, null, 7);
        TaskStatusChange t3 = changedRow();
        assertEquals(SwitchCode.T3, t3.switchCode());
        assertEquals("Auto: revised version submitted (v2 ready, uploaded by Lan)", t3.reason());
        assertFalse(fixEvent().orElseThrow().notifyManagers(), "the revoke notice is the managers' one notice");
    }

    /** Decision 2026-10-03 + R11: in the client round, an uploader T3 may not act for → V7's plain A6 → A2. */
    @Test
    void ac39_inTheClientRoundAnUploaderWithoutTheRightGoesBackToA2() {
        task(TaskStatusCatalog.REVIEW_A6, "CHANGES");
        when(clientLinkRevoker.revoke(eq(WS), eq(ASSET), any())).thenReturn(1);

        readyBy(OTHER);

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, null, 7);
        assertEquals(SwitchCode.ALWAYS_ON, changedRow().switchCode());
        TaskStatusChange t3 = skippedRow(SkipReason.NOT_PERMITTED);
        assertEquals(SwitchCode.T3, t3.switchCode());
        assertTrue(t3.reason().startsWith("Auto: revised version not submitted"), t3.reason());
        verify(eventPublisher, never()).publishEvent(isA(ReviewFixConfirmedEvent.class));
    }

    // ================================================================================ what "Confirm fix done" does

    /**
     * AC36 "Mọi bình luận mở tự đóng. Quản lý được báo": the fix-confirmed listener T3 fires resolves every open note on
     * the cut and tells the managers (TaskManagerResolver, in-app + email) — never the uploader.
     */
    @Test
    void ac36_theT3FixConfirmationResolvesNotesAndTellsTheManagersButNotTheUploader() {
        task(TaskStatusCatalog.REVIEW_A4, null);
        // W5-A: the managers' notice is the shared 11-5 one (TaskStatusNotices) — read it through the real notice path.
        xyz.hustlytasker.notification.StaffNoticeCapture capture = new xyz.hustlytasker.notification.StaffNoticeCapture();
        org.springframework.test.util.ReflectionTestUtils.setField(service, "taskStatusNotices", capture.taskStatusNotices(
                taskManagerResolver, taskStatusHistoryRepository, userRepository, eventPublisher, clock));

        service.onReviewFixConfirmed(new ReviewFixConfirmedEvent(WS, TASK, ASSET, EDITOR, true,
                TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A4, 2, true));

        verify(commentRepository).resolveAllOpenRootCommentsOfAsset(eq(ASSET), any(), eq(EDITOR));
        List<xyz.hustlytasker.notification.service.StaffNotice> notices = capture.delivered();
        assertEquals(List.of(MANAGER), notices.stream().map(xyz.hustlytasker.notification.service.StaffNotice::userId).toList());
        assertEquals(TaskSyncServiceImpl.TITLE_FIX_CONFIRMED, notices.get(0).title());
        assertEquals(NotificationType.TASK_STATUS_CHANGED, notices.get(0).type());
        assertEquals(TASK, notices.get(0).taskId());
        assertTrue(notices.get(0).email(), "11-5: App + email");
        // T3 did it: the text names the cut and the switch.
        assertTrue(notices.get(0).body().startsWith("Version 2 of \"Promo\" finished processing and was submitted automatically"),
                notices.get(0).body());
        assertTrue(notices.get(0).body().contains("(T3)"), notices.get(0).body());
    }

    /** 11-10: the client round's fix (A6 → A7) — its own title, App + email, the uploader never told. */
    @Test
    void the11_10ClientRoundFixTellsTheManagersWithItsOwnTitle() {
        task(TaskStatusCatalog.REVIEW_A7, "CHANGES");
        xyz.hustlytasker.notification.StaffNoticeCapture capture = new xyz.hustlytasker.notification.StaffNoticeCapture();
        org.springframework.test.util.ReflectionTestUtils.setField(service, "taskStatusNotices", capture.taskStatusNotices(
                taskManagerResolver, taskStatusHistoryRepository, userRepository, eventPublisher, clock));

        service.onReviewFixConfirmed(new ReviewFixConfirmedEvent(WS, TASK, ASSET, EDITOR, true,
                TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7, null, false));

        List<xyz.hustlytasker.notification.service.StaffNotice> notices = capture.delivered();
        assertEquals(List.of(MANAGER), notices.stream().map(xyz.hustlytasker.notification.service.StaffNotice::userId).toList());
        assertEquals(xyz.hustlytasker.task.util.TaskStatusNotices.TITLE_CLIENT_FIX_CONFIRMED, notices.get(0).title());
        assertTrue(notices.get(0).body().startsWith("Lan confirmed the client's feedback on \"Promo\" is fixed."),
                notices.get(0).body());
        assertTrue(notices.get(0).email());
    }
}
