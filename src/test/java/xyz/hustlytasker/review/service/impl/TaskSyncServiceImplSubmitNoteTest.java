package xyz.hustlytasker.review.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.GuestSessionRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.util.ClientLinkRevoker;
import xyz.hustlytasker.review.util.ReviewStaffNotifier;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UX core-flow BE-FU (CO-20) without Docker — B4r's submit note means "the note of the latest submission". An automatic move
 * into review that IS a new submission carries no note, so it clears the previous one (note, time, author) right after its
 * CAS won: V1 (C1, a ready cut → A2), V7 with a new cut (→ A2), T3 (A3 → A4) and V7 + T3 (A6 → A7). Every other outcome of a
 * READY keeps it: E1 (Quá hạn is no move into review), C1 off, A2 staying, a lost CAS, a restore or stack (§9.2: no
 * submission), and the client's own Request changes. Confirm fix done and the document path are pinned end to end
 * (ReviewBackendGapsIntegrationTest, TaskManualMoveServiceTest).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskSyncServiceImplSubmitNoteTest {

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
        when(clock.instant()).thenReturn(Instant.parse("2026-10-21T08:00:00Z"));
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
        switches(true, false);
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of(MANAGER));
        when(agencyNotificationDefaults.allows(any(), any(), any())).thenReturn(true);
        when(userRepository.findById(EDITOR)).thenReturn(Optional.of(
                User.builder().id(EDITOR).username("lan").displayName("Lan").build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(anyString(), anyString())).thenReturn(Optional.empty());
    }

    private void switches(boolean c1, boolean t3) {
        AutomationSwitches.Switches d = AutomationSwitches.Switches.defaults(WS);
        AutomationSwitches.Switches s = new AutomationSwitches.Switches(WS, c1, true, true, false, false, null, t3, false,
                d.idleReminders());
        when(automationSwitches.of(WS)).thenReturn(s);
        when(automationSwitches.c2(WS)).thenReturn(true);
    }

    /** A task whose editor submitted with a note before (the note itself lives in the DB; only the clear is checked). */
    private void task(String status, String clientReview) {
        task = Task.builder().id(TASK).workspaceId(WS).title("Promo").status(status).assigneeId(EDITOR)
                .assignedById(MANAGER).deadline(DEADLINE).clientReview(clientReview).version(7).isArchived(false)
                .profileId("profile-1").submitNote("Colour fixed in the intro").build();
    }

    private void readyNewCut() {
        service.syncTaskOnVersionReady(WS, ASSET, VERSION, EDITOR);
    }

    private void assertCleared() {
        verify(taskRepository).setSubmitNote(TASK, null, null, null);
    }

    private void assertKept() {
        verify(taskRepository, never()).setSubmitNote(anyString(), any(), any(), any());
    }

    // ================================================================================ cleared

    @Test
    void v1_aReadyCutMovingTheTaskToReview_clearsTheLastNote_rightAfterItsCas() {
        task(TaskStatusCatalog.IN_PROGRESS, null);

        readyNewCut();

        InOrder order = inOrder(taskRepository);
        order.verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, null, 7);
        order.verify(taskRepository).setSubmitNote(TASK, null, null, null);
    }

    @Test
    void v1_fromRevisionToo() {
        task(TaskStatusCatalog.REVISION, null);
        readyNewCut();
        assertCleared();
    }

    @Test
    void v7_aNewCutWhileTheClientHoldsTheLink_movesToReview_andClears() {
        task(TaskStatusCatalog.REVIEW_A5, "AWAITING");
        when(clientLinkRevoker.revoke(WS, ASSET, task)).thenReturn(1);

        readyNewCut();

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, null, 7);
        assertCleared();
    }

    @Test
    void t3_theRevisedCutSubmittedAutomatically_clears() {
        switches(true, true);
        task(TaskStatusCatalog.REVIEW_A3, null);

        readyNewCut();

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A4, DEADLINE, false, null, 7);
        assertCleared();
    }

    @Test
    void v7AndT3_aRevisedCutInTheClientRound_goesOnToA7_andClears() {
        switches(true, true);
        task(TaskStatusCatalog.REVIEW_A6, "CHANGES");
        when(clientLinkRevoker.revoke(WS, ASSET, task)).thenReturn(1);

        readyNewCut();

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A7, DEADLINE, false, null, 7);
        assertCleared();
    }

    // ================================================================================ kept

    @Test
    void e1_aCutBeforeStart_goesOverdue_notToReview_soTheNoteStays() {
        task(TaskStatusCatalog.ASSIGNED, null);

        readyNewCut();

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.OVERDUE, DEADLINE, false, null, 7);
        assertKept();
    }

    @Test
    void c1Off_nothingMoves_soTheNoteStays() {
        switches(false, false);
        task(TaskStatusCatalog.IN_PROGRESS, null);
        readyNewCut();
        assertKept();
    }

    @Test
    void t3Off_theCutWaitsForConfirmFixDone_soTheNoteStays() {
        task(TaskStatusCatalog.REVIEW_A3, null);
        readyNewCut();
        assertKept();
    }

    @Test
    void alreadyInReview_aCutAtA2MovesNothing_soTheNoteStays() {
        task(TaskStatusCatalog.REVIEW_A2, null);
        readyNewCut();
        assertKept();
    }

    @Test
    void aLostCas_writesNothing() {
        when(taskRepository.casUpdateStatus(eq(TASK), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(0);
        task(TaskStatusCatalog.IN_PROGRESS, null);
        readyNewCut();
        assertKept();
    }

    /** §9.2: a head an admin's restore or stack moved is no submission — V7 still pulls the task back, the note stays. */
    @Test
    void aRestoreOrStack_isNoSubmission_soV7KeepsTheNote() {
        task(TaskStatusCatalog.REVIEW_A5, "AWAITING");
        when(clientLinkRevoker.revoke(WS, ASSET, task)).thenReturn(1);

        service.syncTaskOnVersionReady(WS, ASSET, VERSION, EDITOR, false, 0);

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, null, 7);
        assertKept();
    }

    @Test
    void theClientsRequestChanges_isNoSubmission_soTheNoteStays() {
        task(TaskStatusCatalog.REVIEW_A5, "AWAITING");

        service.syncTaskOnGuestChangesRequested(TASK, null, ASSET, VERSION, "decision-1");

        verify(taskRepository).casUpdateStatus(TASK, TaskStatusCatalog.REVIEW_A6, DEADLINE, false, null, 7);
        assertKept();
    }
}
