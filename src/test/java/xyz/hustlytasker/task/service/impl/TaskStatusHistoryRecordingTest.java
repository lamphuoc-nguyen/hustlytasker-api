package xyz.hustlytasker.task.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.availability.service.AvailabilityCheckerService;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.task.dto.request.AssignTaskRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskStatusRequest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger;
import xyz.hustlytasker.task.repository.TaskRepository;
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
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §14 / §10 / §8 — every status move made by {@code TaskServiceImpl} writes exactly one history row through
 * {@link TaskStatusRecorder}, naming what set it off: the menu (MANUAL), a bulk move, an AI, an assignment, a restore. A
 * "move" to the status the task already has writes nothing.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskStatusHistoryRecordingTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String EDITOR_ID = "editor-1";
    private static final String TASK_ID = "task-1";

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
    @Mock private TaskTransitionGuard taskTransitionGuard;
    @Mock private AvailabilityCheckerService availabilityCheckerService;
    @Mock private xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    @Mock private xyz.hustlytasker.notification.service.AgencyNotificationDefaults agencyNotificationDefaults;
    @Mock private TaskStatusRecorder taskStatusRecorder;
    // Spec v2 W4: updateTaskStatus reads T4 for an editor's move — an @InjectMocks field left null would NPE there.
    @Mock private xyz.hustlytasker.tenant.service.AutomationSwitches automationSwitches;
    // W2/W4: every single-task write response passes through the C3-aware overdue flags — identity here.
    @org.mockito.Mock private xyz.hustlytasker.task.util.TaskDeadlineFlags taskDeadlineFlags;
    // W4 (§9.4/R5): an admin's manual move into A5–A7 asks the review module for a live client link — none by default.
    @org.mockito.Mock private xyz.hustlytasker.task.util.ClientLinkLookup clientLinkLookup;

    @org.mockito.Mock private xyz.hustlytasker.task.resource.TaskResourceService taskResources;
    // V103: availability is asked in the bean clock's frame — the deadline's moment converted to its zone.
    @Mock private java.time.Clock clock;
    @InjectMocks
    private TaskServiceImpl taskService;

    @org.junit.jupiter.api.BeforeEach
    void deadlineFlagsPassThrough() {
        org.mockito.Mockito.lenient().when(taskDeadlineFlags.apply(org.mockito.ArgumentMatchers.any(
                xyz.hustlytasker.task.dto.response.TaskResponse.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @BeforeEach
    void setUp() {
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().id(WORKSPACE_ID).name("Tháng 10/2026").profileId("p-1").status(WorkspaceStatus.ACTIVE).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(ADMIN_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(ADMIN_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.ADMIN).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(EDITOR_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(EDITOR_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.MEMBER).build()));
        when(taskTransitionGuard.canTransition(any(), any())).thenReturn(true);
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
        when(taskRepository.casAssign(anyString(), any(), anyString(), any(), any(), any(), anyInt())).thenReturn(1);
        // R3'/R4 (W1-B): thu hồi đi qua casUnassign (gỡ người nhận + xoá hạn chót trong một câu), không còn casAssign(null).
        when(taskRepository.casUnassign(anyString(), anyString(), any(), anyInt())).thenReturn(1);
        when(availabilityCheckerService.isAvailable(anyString(), anyString(), any())).thenReturn(true);
        when(clock.getZone()).thenReturn(java.time.ZoneOffset.UTC);
        when(clock.instant()).thenReturn(java.time.Instant.parse("2026-10-01T00:00:00Z"));
    }

    private static Task task(String status, String assigneeId, boolean archived) {
        // A deadline keeps assignTask off its "now" fallback (not what these tests are about).
        return Task.builder().id(TASK_ID).title("Video A").workspaceId(WORKSPACE_ID).status(status)
                .assigneeId(assigneeId).isArchived(archived).deadline(java.time.LocalDateTime.of(2026, 10, 10, 18, 0))
                .version(3).build();
    }

    /** First read = the task before the CAS (the access guard), second = the reload after it. */
    private void givenTaskMoves(Task before, Task after) {
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(before), Optional.of(after));
    }

    private TaskStatusChange recordedRow() {
        ArgumentCaptor<TaskStatusChange> row = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(taskStatusRecorder).changed(row.capture());
        return row.getValue();
    }

    private void moveTo(String status) {
        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder().status(status).version(3).build());
    }

    @Test
    void aMenuMoveWritesOneManualRowInTheCallersName() {
        givenTaskMoves(task(TaskStatusCatalog.ASSIGNED, EDITOR_ID, false), task(TaskStatusCatalog.IN_PROGRESS, EDITOR_ID, false));

        moveTo(TaskStatusCatalog.IN_PROGRESS);

        TaskStatusChange row = recordedRow();
        assertEquals(TASK_ID, row.taskId());
        assertEquals(TaskStatusCatalog.ASSIGNED, row.from());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, row.to());
        assertEquals(Trigger.MANUAL, row.trigger());
        assertEquals(ActorType.USER, row.actorType());
        assertEquals(ADMIN_ID, row.actorUserId());
        assertNull(row.switchCode(), "a person moved it — no switch caused it");
    }

    @Test
    void settingTheStatusTheTaskAlreadyHasWritesNoRow() {
        givenTaskMoves(task(TaskStatusCatalog.IN_PROGRESS, EDITOR_ID, false), task(TaskStatusCatalog.IN_PROGRESS, EDITOR_ID, false));

        moveTo(TaskStatusCatalog.IN_PROGRESS);

        verify(taskStatusRecorder, never()).changed(any());
    }

    @Test
    void aBulkMoveIsRecordedAsBulk() {
        givenTaskMoves(task(TaskStatusCatalog.ASSIGNED, EDITOR_ID, false), task(TaskStatusCatalog.IN_PROGRESS, EDITOR_ID, false));

        TaskStatusOrigin.call(Trigger.BULK, ActorType.USER, () -> {
            moveTo(TaskStatusCatalog.IN_PROGRESS);
            return null;
        });

        TaskStatusChange row = recordedRow();
        assertEquals(Trigger.BULK, row.trigger());
        assertEquals(ActorType.USER, row.actorType());
    }

    @Test
    void anAiBulkMoveIsTheAisUnderTheTokenOwner() {
        givenTaskMoves(task(TaskStatusCatalog.ASSIGNED, EDITOR_ID, false), task(TaskStatusCatalog.IN_PROGRESS, EDITOR_ID, false));

        // MCP bulk_update_status: the MCP invoker declares AI, then the bulk service declares BULK — the outer one wins.
        TaskStatusOrigin.call(Trigger.AI, ActorType.AI, () -> TaskStatusOrigin.call(Trigger.BULK, ActorType.USER, () -> {
            moveTo(TaskStatusCatalog.IN_PROGRESS);
            return null;
        }));

        TaskStatusChange row = recordedRow();
        assertEquals(Trigger.AI, row.trigger());
        assertEquals(ActorType.AI, row.actorType());
        assertEquals(ADMIN_ID, row.actorUserId(), "the AI acts under the token owner's user id");
    }

    @Test
    void assigningAWaitingTaskIsRecordedAsAnAssignment() {
        givenTaskMoves(task(TaskStatusCatalog.WAITING_FOR_ASSIGN, null, false), task(TaskStatusCatalog.ASSIGNED, EDITOR_ID, false));

        taskService.assignTask(ADMIN_ID, TASK_ID, AssignTaskRequest.builder().assigneeId(EDITOR_ID).version(3).build());

        TaskStatusChange row = recordedRow();
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, row.from());
        assertEquals(TaskStatusCatalog.ASSIGNED, row.to());
        assertEquals(Trigger.ASSIGNMENT, row.trigger());
        assertEquals(ADMIN_ID, row.actorUserId());
    }

    @Test
    void unassigningIsRecordedAsAnAssignment() {
        givenTaskMoves(task(TaskStatusCatalog.IN_PROGRESS, EDITOR_ID, false), task(TaskStatusCatalog.WAITING_FOR_ASSIGN, null, false));

        taskService.unassignTask(ADMIN_ID, TASK_ID, 3);

        TaskStatusChange row = recordedRow();
        assertEquals(TaskStatusCatalog.IN_PROGRESS, row.from());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, row.to());
        assertEquals(Trigger.ASSIGNMENT, row.trigger());
    }

    @Test
    void restoringACancelledTaskIsRecorded() {
        givenTaskMoves(task(TaskStatusCatalog.CANCELLED, EDITOR_ID, true), task(TaskStatusCatalog.ASSIGNED, EDITOR_ID, false));

        taskService.restoreCancelledTask(ADMIN_ID, TASK_ID, 3);

        TaskStatusChange row = recordedRow();
        assertEquals(TaskStatusCatalog.CANCELLED, row.from());
        assertEquals(TaskStatusCatalog.ASSIGNED, row.to());
        assertEquals(Trigger.MANUAL, row.trigger());
        assertEquals(ADMIN_ID, row.actorUserId());
    }
}
