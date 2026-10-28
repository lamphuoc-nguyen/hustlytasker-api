package xyz.hustlytasker.task.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.task.dto.request.SubmitTaskRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskStatusRequest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskDocumentComment;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger;
import xyz.hustlytasker.task.repository.TaskDocumentCommentRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStaffNotifier;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusOrigin;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.task.util.TaskTransitionGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 W4 through {@code TaskServiceImpl} with the REAL {@link TaskTransitionGuard}: the free status change reads T4
 * for editors only and names DRAG/MANUAL; the guided Start / Submit / Confirm fix done (documents) move exactly one
 * edge, record GUIDED_BUTTON, never read T4, and tell "the manager" (TaskManagerResolver) after commit, never the actor.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskManualMoveServiceTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String EDITOR_ID = "editor-1";
    private static final String TASK_ID = "task-1";
    private static final String LINK = "https://drive.example.com/cut-v2";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 10, 10, 18, 0);

    @Mock private TaskRepository taskRepository;
    @Mock private xyz.hustlytasker.common.fx.FxRateService fxRateService;
    @Mock private UserRepository userRepository;
    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private ClientRepository clientRepository;
    @Mock private NotificationRepository notificationRepository;
    @Mock private NotificationEmailGate notificationEmailGate;
    @Mock private EmailService emailService;
    @Mock private RateLimitService rateLimitService;
    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    @Mock private AgencyNotificationDefaults agencyNotificationDefaults;
    @Mock private TaskStatusRecorder taskStatusRecorder;
    @Mock private AutomationSwitches automationSwitches;
    @Mock private TaskManagerResolver taskManagerResolver;
    @Mock private TaskStaffNotifier taskStaffNotifier;
    @Mock private TaskDocumentCommentRepository taskDocumentCommentRepository;
    @Mock private Clock clock;
    // The real guard: these tests are about the service and the guard working together on every path.
    @Spy private TaskTransitionGuard taskTransitionGuard = new TaskTransitionGuard();
    // W2/W4: every single-task write response passes through the C3-aware overdue flags — identity here.
    @org.mockito.Mock private xyz.hustlytasker.task.util.TaskDeadlineFlags taskDeadlineFlags;
    // W4 (§9.4/R5): an admin's manual move into A5–A7 asks the review module for a live client link — none by default.
    @org.mockito.Mock private xyz.hustlytasker.task.util.ClientLinkLookup clientLinkLookup;
    // W3-A (§9.4): an admin's manual move into A5 is a send — the review module's chain, stubbed here.
    @org.mockito.Mock private xyz.hustlytasker.task.util.ClientSender clientSender;
    // S3B-003: does the task hold work to review? Yes by default (see setUp); a test says no to try the refusal.
    @org.mockito.Mock private xyz.hustlytasker.task.util.TaskSubmissionLookup taskSubmissionLookup;

    @org.mockito.Mock private xyz.hustlytasker.task.resource.TaskResourceService taskResources;
    @InjectMocks
    private TaskServiceImpl taskService;

    @org.junit.jupiter.api.BeforeEach
    void deadlineFlagsPassThrough() {
        org.mockito.Mockito.lenient().when(taskDeadlineFlags.apply(org.mockito.ArgumentMatchers.any(
                xyz.hustlytasker.task.dto.response.TaskResponse.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @BeforeEach
    void setUp() {
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(Workspace.builder().id(WORKSPACE_ID)
                .name("Tháng 10/2026").profileId("p-1").status(WorkspaceStatus.ACTIVE).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(ADMIN_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(ADMIN_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.ADMIN).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(EDITOR_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(EDITOR_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.MEMBER).build()));
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
        when(taskSubmissionLookup.hasWorkToReview(any(Task.class))).thenReturn(true);
        // "The manager" includes the editor here on purpose: the actor must still never be told about their own move.
        when(taskManagerResolver.managersOf(any(Task.class))).thenReturn(List.of(ADMIN_ID, EDITOR_ID));
        when(agencyNotificationDefaults.allows(any(), any(), any())).thenReturn(true);
        when(clock.instant()).thenReturn(Instant.parse("2026-10-04T03:00:00Z"));
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        // W5-A: the move's notices are built by TaskStatusNotices and handed to the (mocked) TaskStaffNotifier in ONE send.
        org.springframework.test.util.ReflectionTestUtils.setField(taskService, "taskStatusNotices",
                new xyz.hustlytasker.task.util.TaskStatusNotices(taskManagerResolver, taskStaffNotifier,
                        org.mockito.Mockito.mock(xyz.hustlytasker.task.repository.TaskStatusHistoryRepository.class),
                        userRepository, eventPublisher, clock));
    }

    /** W5-A: the task-level events (TaskCompletedEvent, TaskFixConfirmedEvent) of the moves. */
    private final org.springframework.context.ApplicationEventPublisher eventPublisher =
            org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class);

    private static Task task(String status, TaskKind kind, String productLink) {
        return Task.builder().id(TASK_ID).title("Video A").workspaceId(WORKSPACE_ID).status(status).kind(kind)
                .assigneeId(EDITOR_ID).assignedById(ADMIN_ID).productLink(productLink).deadline(DEADLINE)
                .isArchived(false).version(3).build();
    }

    private static Task task(String status) {
        return task(status, TaskKind.MEDIA, null);
    }

    /** First read = the access guard, second = the reload after the CAS. */
    private void givenMove(Task before, Task after) {
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(before), Optional.of(after));
    }

    private TaskStatusChange recordedRow() {
        ArgumentCaptor<TaskStatusChange> row = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(taskStatusRecorder).changed(row.capture());
        return row.getValue();
    }

    @SuppressWarnings("unchecked")
    private List<TaskStaffNotifier.Notice> managerNotices() {
        ArgumentCaptor<Collection<TaskStaffNotifier.Notice>> sent = ArgumentCaptor.forClass(Collection.class);
        verify(taskStaffNotifier).send(sent.capture());
        return List.copyOf(sent.getValue());
    }

    private ErrorCode refusal(org.junit.jupiter.api.function.Executable call) {
        return assertThrows(AppException.class, call).getErrorCode();
    }

    // ================================================================================================ guided Start

    @Test
    void g3_startMovesTheEditorsTaskToInProgress_recordsAGuidedButton_andTellsTheManagerNotTheEditor() {
        givenMove(task(TaskStatusCatalog.ASSIGNED), task(TaskStatusCatalog.IN_PROGRESS));

        taskService.startTask(EDITOR_ID, TASK_ID, 3);

        verify(taskRepository).casUpdateStatus(TASK_ID, TaskStatusCatalog.IN_PROGRESS, DEADLINE, false, null, 3);
        TaskStatusChange row = recordedRow();
        assertEquals(Trigger.GUIDED_BUTTON, row.trigger());
        assertEquals(ActorType.USER, row.actorType());
        assertEquals(EDITOR_ID, row.actorUserId());
        List<TaskStaffNotifier.Notice> notices = managerNotices();
        assertEquals(1, notices.size());
        assertEquals(ADMIN_ID, notices.get(0).userId());
        assertEquals(NotificationType.TASK_STARTED, notices.get(0).type());
        assertEquals(TaskServiceImpl.TITLE_STARTED, notices.get(0).title());
        assertEquals(TASK_ID, notices.get(0).taskId());
        // §18.4: Start is the locked editor's way forward — T4 is never even read.
        verify(automationSwitches, never()).t4(any());
    }

    @Test
    void startIsTheEditorsOwnButton_anAdminWhoIsNotTheEditorIsRefused() {
        givenMove(task(TaskStatusCatalog.ASSIGNED), task(TaskStatusCatalog.IN_PROGRESS));

        assertEquals(ErrorCode.TASK_NOT_ASSIGNEE, refusal(() -> taskService.startTask(ADMIN_ID, TASK_ID, 3)));
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
    }

    @Test
    void aLostRaceOnStartIsAVersionConflict_R7() {
        // Someone else changed the task meanwhile (it is still not started): a real conflict.
        givenMove(task(TaskStatusCatalog.ASSIGNED), task(TaskStatusCatalog.ASSIGNED));
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(0);

        assertEquals(ErrorCode.TASK_VERSION_CONFLICT, refusal(() -> taskService.startTask(EDITOR_ID, TASK_ID, 2)));
        verify(taskStatusRecorder, never()).changed(any());
    }

    @Test
    void startGate_aStartThatLosesTheRaceToTheEditorsOwnStart_answersTheStartedTask_withoutASecondRow() {
        // Double click: the other request won the CAS and the task is now this editor's, In progress.
        givenMove(task(TaskStatusCatalog.ASSIGNED), task(TaskStatusCatalog.IN_PROGRESS));
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(0);

        assertEquals(TaskStatusCatalog.IN_PROGRESS, taskService.startTask(EDITOR_ID, TASK_ID, 3).getStatus());
        verify(taskStatusRecorder, never()).changed(any());
        verify(taskStaffNotifier, never()).send(any());
    }

    @Test
    void startGate_aRepeatedStartOnTheEditorsTaskInProgress_answersItAsItIs_noMoveNoRow() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.IN_PROGRESS));

        assertEquals(TaskStatusCatalog.IN_PROGRESS, taskService.startTask(EDITOR_ID, TASK_ID, 4).getStatus());
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
        verify(taskStatusRecorder, never()).changed(any());
    }

    // =============================================================================================== guided Submit

    @Test
    void submitWithALinkMovesToA2_keepsTheDeadlineAndTheLink_andTheManagerSeesTheLink() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, LINK));

        taskService.submitTask(EDITOR_ID, TASK_ID, SubmitTaskRequest.builder().version(3).productLink(" " + LINK + " ")
                .notes("v2 có sửa màu").build());

        verify(taskRepository).casUpdateStatus(TASK_ID, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, LINK, 3);
        // §9.4 (V69): the editor's "submit by link" is theirs — the send will replace it with the review link.
        verify(taskRepository).setProductLinkSource(TASK_ID, xyz.hustlytasker.task.entity.ProductLinkSource.EDITOR);
        assertEquals(Trigger.GUIDED_BUTTON, recordedRow().trigger());
        List<TaskStaffNotifier.Notice> notices = managerNotices();
        assertEquals(List.of(ADMIN_ID), notices.stream().map(TaskStaffNotifier.Notice::userId).toList());
        assertEquals(TaskServiceImpl.TITLE_SUBMITTED, notices.get(0).title());
        assertTrue(notices.get(0).body().contains(LINK), notices.get(0).body());
        assertTrue(notices.get(0).body().contains("v2 có sửa màu"));
        verify(automationSwitches, never()).t4(any());
    }

    @Test
    void submitWithoutALinkKeepsTheOneTheTaskHas() {
        givenMove(task(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, LINK), task(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, LINK));

        taskService.submitTask(EDITOR_ID, TASK_ID, SubmitTaskRequest.builder().version(3).build());

        verify(taskRepository).casUpdateStatus(TASK_ID, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, LINK, 3);
    }

    // ================================================================== UX core-flow B4r: the submit note on the task

    /** The mocked clock's instant (2026-10-04T03:00Z) in its zone (UTC). */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 4, 3, 0);

    @Test
    void b4r_submitWithANoteStoresItTrimmed_withTheTimeAndTheAuthor() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2));

        taskService.submitTask(EDITOR_ID, TASK_ID, SubmitTaskRequest.builder().version(3)
                .notes("  v2: colour fixed in the intro  ").build());

        verify(taskRepository).setSubmitNote(TASK_ID, "v2: colour fixed in the intro", NOW, EDITOR_ID);
    }

    /** A Submit without a note (none, or blank) clears the last one, so an old note never reads as current. */
    @Test
    void b4r_submitWithoutANoteClearsTheLastOne() {
        givenMove(task(TaskStatusCatalog.REVIEW_A4), task(TaskStatusCatalog.REVIEW_A2));
        taskService.submitTask(EDITOR_ID, TASK_ID, SubmitTaskRequest.builder().version(3).notes("   ").build());

        givenMove(task(TaskStatusCatalog.REVIEW_A4), task(TaskStatusCatalog.REVIEW_A2));
        taskService.submitTask(EDITOR_ID, TASK_ID, SubmitTaskRequest.builder().version(3).build());

        verify(taskRepository, org.mockito.Mockito.times(2)).setSubmitNote(TASK_ID, null, null, null);
    }

    /** An admin pressing Submit on their own behalf writes the note as theirs (submitNoteById names who wrote it). */
    @Test
    void b4r_anAdminsSubmitNoteIsTheAdmins() {
        givenMove(task(TaskStatusCatalog.REVIEW_A4), task(TaskStatusCatalog.REVIEW_A2));

        taskService.submitTask(ADMIN_ID, TASK_ID, SubmitTaskRequest.builder().version(3).notes("Checked, ready").build());

        verify(taskRepository).setSubmitNote(TASK_ID, "Checked, ready", NOW, ADMIN_ID);
    }

    /** A refused Submit (Start first) writes nothing — the guard runs before any write. */
    @Test
    void b4r_aRefusedSubmitWritesNoNote() {
        givenMove(task(TaskStatusCatalog.ASSIGNED), task(TaskStatusCatalog.ASSIGNED));

        assertEquals(ErrorCode.TASK_START_REQUIRED, refusal(() -> taskService.submitTask(EDITOR_ID, TASK_ID,
                SubmitTaskRequest.builder().version(3).notes("too early").build())));

        verify(taskRepository, never()).setSubmitNote(anyString(), any(), any(), any());
    }

    /** The editor's own delivery by link through the status menu (In progress → In Revisions) carries its note. */
    @Test
    void b4r_theEditorsOwnDeliveryMoveCarriesItsNote() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVISION, TaskKind.MEDIA, LINK));

        taskService.updateTaskStatus(EDITOR_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVISION).version(3).productLink(LINK).notes("Rendered at 4K").build());

        verify(taskRepository).setSubmitNote(TASK_ID, "Rendered at 4K", NOW, EDITOR_ID);
    }

    /** The editor's own move into Submitted for review is a submission too: without a note it clears the last one. */
    @Test
    void b4r_theEditorsMoveIntoSubmittedForReviewWithoutANoteClearsIt() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2));

        taskService.updateTaskStatus(EDITOR_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A2).version(3).build());

        verify(taskRepository).setSubmitNote(TASK_ID, null, null, null);
    }

    /** A manager's move is no submission: their notes go to the editor's notice as before, the task's note stays. */
    @Test
    void b4r_aManagersMoveNeverTouchesTheSubmitNote() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2));
        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A2).version(3).notes("Moved for you").build());

        // Nor an editor's move that is not a delivery (back to In progress).
        givenMove(task(TaskStatusCatalog.REVISION), task(TaskStatusCatalog.IN_PROGRESS));
        taskService.updateTaskStatus(EDITOR_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.IN_PROGRESS).version(3).notes("Reworking").build());

        verify(taskRepository, never()).setSubmitNote(anyString(), any(), any(), any());
    }

    @Test
    void submitRefusesALinkThatIsNotHttp() {
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task(TaskStatusCatalog.IN_PROGRESS)));

        for (String bad : List.of("javascript:alert(1)", "drive.example.com/x", "ftp://x.example/y")) {
            assertEquals(ErrorCode.TASK_HANDOFF_LINK_INVALID, refusal(() -> taskService.submitTask(EDITOR_ID, TASK_ID,
                    SubmitTaskRequest.builder().version(3).productLink(bad).build())), bad);
        }
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
    }

    @Test
    void e1_submitFromNhanTaskAsksForStartFirst_andQuaHanIsTheManagers() {
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task(TaskStatusCatalog.ASSIGNED)));
        assertEquals(ErrorCode.TASK_START_REQUIRED, refusal(() -> taskService.submitTask(EDITOR_ID, TASK_ID,
                SubmitTaskRequest.builder().version(3).build())));

        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task(TaskStatusCatalog.OVERDUE)));
        assertEquals(ErrorCode.TASK_OVERDUE_MANAGER_DECIDES, refusal(() -> taskService.submitTask(EDITOR_ID, TASK_ID,
                SubmitTaskRequest.builder().version(3).build())));
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
    }

    // ============================================================================== free status change (menu / drag)

    @Test
    void ac40_anEditorsMenuMoveIsRefusedWhileT4IsOn() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2));
        when(automationSwitches.t4(WORKSPACE_ID)).thenReturn(true);

        assertEquals(ErrorCode.TASK_STATUS_LOCKED_FOR_EDITORS, refusal(() -> taskService.updateTaskStatus(EDITOR_ID, TASK_ID,
                UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVIEW_A2).version(3)
                        .via(UpdateTaskStatusRequest.Via.DRAG).build())));
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
    }

    @Test
    void anAdminIsNeverLocked_T4IsNotEvenRead() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2));
        when(automationSwitches.t4(WORKSPACE_ID)).thenReturn(true);

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A2).version(3).build());

        verify(automationSwitches, never()).t4(any());
        assertEquals(Trigger.MANUAL, recordedRow().trigger(), "no via = the status menu");
    }

    @Test
    void ac41_anEditorsDragIsRecordedAsADrag() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2));

        taskService.updateTaskStatus(EDITOR_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A2).version(3).via(UpdateTaskStatusRequest.Via.DRAG).build());

        TaskStatusChange row = recordedRow();
        assertEquals(Trigger.DRAG, row.trigger());
        assertEquals(EDITOR_ID, row.actorUserId());
        // The same notice as the Submit button — it is the editor's submission either way.
        assertEquals(TaskServiceImpl.TITLE_SUBMITTED, managerNotices().get(0).title());
    }

    // ====================================================== S3B-003: a hand-in needs something to review, on every path

    @Test
    void s3b003_theEditorsMenuMoveIntoReviewIsRefusedWhenThereIsNothingToReview_andWritesNothing() {
        when(taskSubmissionLookup.hasWorkToReview(any(Task.class))).thenReturn(false);
        // Every read finds the task still In progress: nothing was written, so each attempt starts from there.
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task(TaskStatusCatalog.IN_PROGRESS)));

        assertEquals(ErrorCode.TASK_SUBMISSION_REQUIRED, refusal(() -> taskService.updateTaskStatus(EDITOR_ID, TASK_ID,
                UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVIEW_A2).version(3).build())));
        assertEquals(ErrorCode.TASK_SUBMISSION_REQUIRED, refusal(() -> taskService.updateTaskStatus(EDITOR_ID, TASK_ID,
                UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVIEW_A2).version(3)
                        .via(UpdateTaskStatusRequest.Via.DRAG).build())));
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
        verify(taskStatusRecorder, never()).changed(any());
    }

    @Test
    void s3b003_aLinkOnTheMoveOrOnTheTaskSettlesIt_withoutAskingTheReviewModule() {
        when(taskSubmissionLookup.hasWorkToReview(any(Task.class))).thenThrow(new AssertionError("must not be asked"));
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, LINK));
        taskService.updateTaskStatus(EDITOR_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A2).version(3).productLink(LINK).build());
        verify(taskRepository).casUpdateStatus(TASK_ID, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, LINK, 3);
    }

    @Test
    void s3b003_theDeliveryFolderIsNotASubmission_andAManagersMoveIsNotAsked() {
        when(taskSubmissionLookup.hasWorkToReview(any(Task.class))).thenReturn(false);
        Task withFolderOnly = task(TaskStatusCatalog.IN_PROGRESS);
        withFolderOnly.setFileLink("https://drive.example.com/delivery-folder");
        givenMove(withFolderOnly, task(TaskStatusCatalog.REVIEW_A2));
        assertEquals(ErrorCode.TASK_SUBMISSION_REQUIRED, refusal(() -> taskService.updateTaskStatus(EDITOR_ID, TASK_ID,
                UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVIEW_A2).version(3).build())));

        // §10: a manager places a task anywhere.
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2));
        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A2).version(3).build());
        verify(taskRepository).casUpdateStatus(TASK_ID, TaskStatusCatalog.REVIEW_A2, DEADLINE, false, null, 3);
    }

    @Test
    void s3b003_theSubmitButtonAsksTheSameThing_forAnEditorAndForAManager() {
        when(taskSubmissionLookup.hasWorkToReview(any(Task.class))).thenReturn(false);
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task(TaskStatusCatalog.IN_PROGRESS)));

        assertEquals(ErrorCode.TASK_SUBMISSION_REQUIRED,
                refusal(() -> taskService.submitTask(EDITOR_ID, TASK_ID, SubmitTaskRequest.builder().version(3).build())));
        assertEquals(ErrorCode.TASK_SUBMISSION_REQUIRED,
                refusal(() -> taskService.submitTask(ADMIN_ID, TASK_ID, SubmitTaskRequest.builder().version(3).build())));
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
        verify(taskRepository, never()).setProductLinkSource(anyString(), any());
        verify(taskRepository, never()).setSubmitNote(anyString(), any(), any(), any());
    }

    @Test
    void aBulkDragStillRecordsBulk_theOutermostOriginWins() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2));

        TaskStatusOrigin.call(Trigger.BULK, ActorType.USER, () -> taskService.updateTaskStatus(ADMIN_ID, TASK_ID,
                UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVIEW_A2).version(3)
                        .via(UpdateTaskStatusRequest.Via.DRAG).build()));

        assertEquals(Trigger.BULK, recordedRow().trigger());
    }

    @Test
    void ac42_anEditorCannotMoveTheirTaskIntoTheClientRound() {
        givenMove(task(TaskStatusCatalog.REVIEW_A6), task(TaskStatusCatalog.REVIEW_A7));

        assertEquals(ErrorCode.TASK_ADMIN_ONLY_STATUS, refusal(() -> taskService.updateTaskStatus(EDITOR_ID, TASK_ID,
                UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVIEW_A7).version(3).build())));
    }

    @Test
    void r1_aBulkMoveNeverReopensACompletedTask_butTheAdminsOwnMenuMoveDoes() {
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task(TaskStatusCatalog.COMPLETED)));
        assertEquals(ErrorCode.TASK_REOPEN_EXPLICIT_ONLY, refusal(() -> TaskStatusOrigin.call(Trigger.BULK, ActorType.USER,
                () -> taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                        .status(TaskStatusCatalog.IN_PROGRESS).version(3).build()))));
        assertEquals(ErrorCode.TASK_REOPEN_EXPLICIT_ONLY, refusal(() -> TaskStatusOrigin.call(Trigger.AI, ActorType.AI,
                () -> taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                        .status(TaskStatusCatalog.IN_PROGRESS).version(3).build()))));

        givenMove(task(TaskStatusCatalog.COMPLETED), task(TaskStatusCatalog.IN_PROGRESS));
        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.IN_PROGRESS).version(3).build());
        verify(taskRepository).casUpdateStatus(eq(TASK_ID), eq(TaskStatusCatalog.IN_PROGRESS), any(), anyBoolean(), any(), anyInt());
    }

    /**
     * W3-A (§9.4, item 4): an admin's move into A5 — menu, drag, bulk, MCP — is a send. TaskService hands it to the
     * review module's chain (ClientSender) with the caller's version, the delivery link the move carries and the trigger;
     * it writes no bare status (no casUpdateStatus) and no second history row of its own. The live link is not asked.
     */
    @Test
    void w3a_anAdminsMoveIntoA5IsASendThroughTheClientSender() {
        Task before = task(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, "https://typed.example/cut");
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(before));
        when(clientSender.sendOnStatusMove(eq(ADMIN_ID), any(Task.class), eq(3), any(), anyBoolean(), any()))
                .thenReturn(task(TaskStatusCatalog.REVIEW_A5));

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A5).version(3).via(UpdateTaskStatusRequest.Via.DRAG).build());

        ArgumentCaptor<TaskStatusChange> history = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(clientSender).sendOnStatusMove(eq(ADMIN_ID), eq(before), eq(3), eq("https://typed.example/cut"),
                eq(false), history.capture());
        assertEquals(Trigger.DRAG, history.getValue().trigger());
        assertEquals(ActorType.USER, history.getValue().actorType());
        assertEquals(ADMIN_ID, history.getValue().actorUserId());
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
        verify(taskStatusRecorder, never()).changed(any());
        verify(clientLinkLookup, never()).hasLiveClientLink(anyString(), anyString());
    }

    /**
     * §9.4 (W3 fix, V69): who wrote the delivery link travels with the send — a link the admin types on THIS move is a
     * manager's (kept), one the task already had from the editor's submission is not (replaced by the review link).
     */
    @Test
    void w3fix_theSendKnowsWhetherAManagerTypedTheDeliveryLink() {
        Task before = task(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, "https://drive.example/editor-render");
        before.setProductLinkSource(xyz.hustlytasker.task.entity.ProductLinkSource.EDITOR);
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(before));
        when(clientSender.sendOnStatusMove(eq(ADMIN_ID), any(Task.class), eq(3), any(), anyBoolean(), any()))
                .thenReturn(task(TaskStatusCatalog.REVIEW_A5));

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A5).version(3).build());
        verify(clientSender).sendOnStatusMove(eq(ADMIN_ID), eq(before), eq(3), eq("https://drive.example/editor-render"),
                eq(false), any());

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A5).version(3).productLink("https://frame.example/typed").build());
        verify(clientSender).sendOnStatusMove(eq(ADMIN_ID), eq(before), eq(3), eq("https://frame.example/typed"),
                eq(true), any());
    }

    /** §9.4 (V69): an editor's move carrying a link records it as the editor's; an admin's as a manager's. */
    @Test
    void w3fix_aStatusMoveCarryingALinkRecordsWhoWroteIt() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVISION));
        taskService.updateTaskStatus(EDITOR_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVISION).version(3).productLink("https://drive.example/render").build());
        verify(taskRepository).setProductLinkSource(TASK_ID, xyz.hustlytasker.task.entity.ProductLinkSource.EDITOR);

        givenMove(task(TaskStatusCatalog.REVIEW_A2), task(TaskStatusCatalog.REVIEW_A4));
        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A4).version(3).productLink("https://drive.example/final").build());
        verify(taskRepository).setProductLinkSource(TASK_ID, xyz.hustlytasker.task.entity.ProductLinkSource.MANAGER);
    }

    /** W3-A: bulk and AI declare themselves — the send's history row says so; the chain's refusal reaches the caller. */
    @Test
    void w3a_bulkAndAiMovesIntoA5AreSendsToo_andNothingToSendIsRefused() {
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task(TaskStatusCatalog.REVIEW_A2)));
        when(clientSender.sendOnStatusMove(anyString(), any(Task.class), anyInt(), any(), anyBoolean(), any()))
                .thenReturn(task(TaskStatusCatalog.REVIEW_A5));
        TaskStatusOrigin.call(Trigger.AI, ActorType.AI, () -> taskService.updateTaskStatus(ADMIN_ID, TASK_ID,
                UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVIEW_A5).version(3).build()));
        ArgumentCaptor<TaskStatusChange> history = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(clientSender).sendOnStatusMove(anyString(), any(Task.class), anyInt(), any(), anyBoolean(), history.capture());
        assertEquals(Trigger.AI, history.getValue().trigger());
        assertEquals(ActorType.AI, history.getValue().actorType());

        when(clientSender.sendOnStatusMove(anyString(), any(Task.class), anyInt(), any(), anyBoolean(), any()))
                .thenThrow(new AppException(ErrorCode.TASK_CLIENT_REVIEW_NOTHING_TO_SEND));
        assertEquals(ErrorCode.TASK_CLIENT_REVIEW_NOTHING_TO_SEND, refusal(() -> TaskStatusOrigin.call(Trigger.BULK,
                ActorType.USER, () -> taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                        .status(TaskStatusCatalog.REVIEW_A5).version(3).build()))));
    }

    /** R6: an editor never sends through a status move, whatever the link — refused before the chain is asked. */
    @Test
    void w3a_anEditorsMoveIntoA5IsRefusedBeforeAnySend() {
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task(TaskStatusCatalog.REVIEW_A2)));
        assertEquals(ErrorCode.TASK_ADMIN_ONLY_STATUS, refusal(() -> taskService.updateTaskStatus(EDITOR_ID, TASK_ID,
                UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVIEW_A5).version(3).build())));
        verify(clientSender, never()).sendOnStatusMove(anyString(), any(Task.class), anyInt(), any(), anyBoolean(), any());
    }

    /**
     * §9.4/R5: for A6/A7 "live" is the link itself (ClientLinkLookup), not the "sent" mark — a link the admin revoked on the
     * Storage page, or one that expired, leaves the mark set. With a working link the admin's drag into A6 goes through.
     */
    @Test
    void theLiveLinkIsAskedOfTheLinkNotOfTheSentMark() {
        Task marked = task(TaskStatusCatalog.REVIEW_A5);
        marked.setClientReview("AWAITING");
        givenMove(marked, task(TaskStatusCatalog.REVIEW_A6));
        when(clientLinkLookup.hasLiveClientLink(WORKSPACE_ID, TASK_ID)).thenReturn(false);
        assertEquals(ErrorCode.TASK_CLIENT_REVIEW_SEND_REQUIRED, refusal(() -> taskService.updateTaskStatus(ADMIN_ID, TASK_ID,
                UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVIEW_A6).version(3).build())));

        givenMove(task(TaskStatusCatalog.REVIEW_A5), task(TaskStatusCatalog.REVIEW_A6));
        when(clientLinkLookup.hasLiveClientLink(WORKSPACE_ID, TASK_ID)).thenReturn(true);
        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A6).version(3).via(UpdateTaskStatusRequest.Via.DRAG).build());
        verify(taskRepository).casUpdateStatus(eq(TASK_ID), eq(TaskStatusCatalog.REVIEW_A6), any(), anyBoolean(), any(), anyInt());
    }

    /** Only asked when it matters: an admin moving INTO the client group. */
    @Test
    void theLinkIsNotLookedUpForAnOrdinaryMove() {
        givenMove(task(TaskStatusCatalog.REVIEW_A2), task(TaskStatusCatalog.IN_PROGRESS));
        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.IN_PROGRESS).version(3).build());
        verify(clientLinkLookup, never()).hasLiveClientLink(anyString(), anyString());
    }

    /**
     * R1/R6 (W4 review): assigning writes Nhận task, unassigning Đang đợi giao — on a Hoàn tất task that reopens
     * payroll-counted work, or strips its paid editor, as a side effect. Refused on every path; reopen first.
     */
    @Test
    void r1_assigningOrUnassigningACompletedTaskIsRefusedOnEveryPath() {
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task(TaskStatusCatalog.COMPLETED)));
        xyz.hustlytasker.task.dto.request.AssignTaskRequest assign = xyz.hustlytasker.task.dto.request.AssignTaskRequest
                .builder().assigneeId(EDITOR_ID).version(3).build();

        assertEquals(ErrorCode.TASK_COMPLETED_REOPEN_FIRST, refusal(() -> taskService.assignTask(ADMIN_ID, TASK_ID, assign)));
        assertEquals(ErrorCode.TASK_COMPLETED_REOPEN_FIRST, refusal(() -> taskService.unassignTask(ADMIN_ID, TASK_ID, 3)));
        for (Trigger origin : List.of(Trigger.BULK, Trigger.AI)) {
            assertEquals(ErrorCode.TASK_COMPLETED_REOPEN_FIRST, refusal(() -> TaskStatusOrigin.call(origin, ActorType.USER,
                    () -> taskService.assignTask(ADMIN_ID, TASK_ID, assign))), origin.name());
            assertEquals(ErrorCode.TASK_COMPLETED_REOPEN_FIRST, refusal(() -> TaskStatusOrigin.call(origin, ActorType.USER,
                    () -> taskService.unassignTask(ADMIN_ID, TASK_ID, 3))), origin.name());
        }
        verify(taskRepository, never()).casAssign(anyString(), anyString(), anyString(), any(), any(), anyString(), anyInt());
        verify(taskRepository, never()).casUnassign(anyString(), anyString(), any(), anyInt());
    }

    /** §9.6/§13 (W2 review): a move's own response carries the workspace's C3 like the next read will (no flicker). */
    @Test
    void theMovesResponsePassesThroughTheC3AwareFlags() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2));
        taskService.updateTaskStatus(EDITOR_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A2).version(3).build());
        verify(taskDeadlineFlags).apply(any(xyz.hustlytasker.task.dto.response.TaskResponse.class));
    }

    @Test
    void anAdminDraggingIntoInRevisionsNeedsNoLink_onlyTheEditorsSubmissionDoes() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVISION));
        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVISION).version(3).via(UpdateTaskStatusRequest.Via.DRAG).build());
        verify(taskRepository).casUpdateStatus(eq(TASK_ID), eq(TaskStatusCatalog.REVISION), any(), anyBoolean(), any(), anyInt());

        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVISION));
        assertEquals(ErrorCode.TASK_PRODUCT_LINK_REQUIRED, refusal(() -> taskService.updateTaskStatus(EDITOR_ID, TASK_ID,
                UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVISION).version(3).build())));
    }

    @Test
    void anAdminMovingTheTaskToA2IsNotTheEditorsSubmission_theEditorIsToldInstead() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.REVIEW_A2));

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVIEW_A2).version(3).build());

        // W5-A: one send, the editor only (no manager "submitted" notice), with the task to open; nothing in-transaction.
        List<TaskStaffNotifier.Notice> notices = managerNotices();
        assertEquals(List.of(EDITOR_ID), notices.stream().map(TaskStaffNotifier.Notice::userId).toList());
        assertEquals(xyz.hustlytasker.task.util.TaskStatusNotices.TITLE_STATUS_CHANGED, notices.get(0).title());
        assertEquals("\"Video A\" moved to Submitted for review.", notices.get(0).body());
        assertEquals(TASK_ID, notices.get(0).taskId());
        verify(notificationRepository, never()).save(any());
    }

    @Test
    void anEditorIsNotToldAboutTheirOwnMove() {
        givenMove(task(TaskStatusCatalog.IN_PROGRESS), task(TaskStatusCatalog.OVERDUE));

        taskService.updateTaskStatus(EDITOR_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.OVERDUE).version(3).build());

        verify(notificationRepository, never()).save(any());
        // 11-G1: the move's only notice would be the editor's own "status changed" — none is built for the actor.
        verify(taskStaffNotifier, never()).send(org.mockito.ArgumentMatchers.argThat(n -> !n.isEmpty()));
    }

    // ==================================================================================== Confirm fix done (document)

    @Test
    void v3_confirmFixOnADocumentMovesA3ToA4_resolvesTheOpenRemarks_andEmailsTheManager() {
        givenMove(task(TaskStatusCatalog.REVIEW_A3, TaskKind.DOCUMENT, null), task(TaskStatusCatalog.REVIEW_A4, TaskKind.DOCUMENT, null));
        TaskDocumentComment openRemark = note("c1", null, TaskDocumentComment.COMMENT, TaskDocumentComment.OPEN);
        TaskDocumentComment openSuggestion = note("c2", null, TaskDocumentComment.SUGGESTION, TaskDocumentComment.OPEN);
        TaskDocumentComment reply = note("c3", "c1", TaskDocumentComment.COMMENT, TaskDocumentComment.OPEN);
        TaskDocumentComment alreadyResolved = note("c4", null, TaskDocumentComment.COMMENT, TaskDocumentComment.RESOLVED);
        when(taskDocumentCommentRepository.findByWorkspaceIdAndTaskIdOrderByCreatedAtAsc(WORKSPACE_ID, TASK_ID))
                .thenReturn(List.of(openRemark, openSuggestion, reply, alreadyResolved));

        taskService.confirmDocumentFix(EDITOR_ID, TASK_ID, 3);

        verify(taskRepository).casUpdateStatus(TASK_ID, TaskStatusCatalog.REVIEW_A4, DEADLINE, false, null, 3);
        // BE-FU (CO-20): the fix is a new submission without a note — the last submission's note is cleared with the move.
        verify(taskRepository).setSubmitNote(TASK_ID, null, null, null);
        assertEquals(Trigger.GUIDED_BUTTON, recordedRow().trigger());
        assertEquals(TaskDocumentComment.RESOLVED, openRemark.getStatus());
        assertEquals(EDITOR_ID, openRemark.getResolvedById());
        assertEquals(TaskDocumentComment.OPEN, openSuggestion.getStatus(), "a suggestion is closed by accept/reject only");
        assertEquals(TaskDocumentComment.OPEN, reply.getStatus());
        List<TaskStaffNotifier.Notice> notices = managerNotices();
        assertEquals(List.of(ADMIN_ID), notices.stream().map(TaskStaffNotifier.Notice::userId).toList());
        assertEquals(TaskServiceImpl.TITLE_FIX_CONFIRMED, notices.get(0).title());
        assertTrue(notices.get(0).email(), "V3: app + email, like the review page's Confirm fix done");
        verify(automationSwitches, never()).t4(any());
    }

    @Test
    void confirmFixOnAVideoTaskBelongsToTheReviewPage() {
        givenMove(task(TaskStatusCatalog.REVIEW_A3), task(TaskStatusCatalog.REVIEW_A4));

        assertEquals(ErrorCode.TASK_NOT_DOCUMENT, refusal(() -> taskService.confirmDocumentFix(EDITOR_ID, TASK_ID, 3)));
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
        verify(taskRepository, never()).setSubmitNote(anyString(), any(), any(), any());
    }

    private static TaskDocumentComment note(String id, String parentId, String kind, String status) {
        TaskDocumentComment c = new TaskDocumentComment();
        c.setId(id);
        c.setParentId(parentId);
        c.setKind(kind);
        c.setStatus(status);
        return c;
    }
}
