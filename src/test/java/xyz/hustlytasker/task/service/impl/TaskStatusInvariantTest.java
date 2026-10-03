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
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.request.AssignTaskRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskStatusRequest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.rank.MonthlyRankQuery;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskTransitionGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * C4 (bảng rule × path, dòng 1) — bất biến status ↔ assigneeId trên path D1.
 *
 * <p>D1 từng là path DUY NHẤT bỏ trống bất biến này: B1/B2/C1/C2 đều suy status từ assignee, còn
 * `PATCH /status` thì nhận thẳng chuỗi client gửi lên, nên set `Đang đợi giao` cho task còn assignee
 * (hoặc `Nhận task` cho task trống) đều lọt. Test này pin lại hành vi derive đã chốt ở Bước 8 —
 * derive chứ không reject, để B1 và D1 dùng chung đúng một luật.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskStatusInvariantTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String TASK_ID = "task-1";

    @Mock private TaskRepository taskRepository;

    @Mock private xyz.hustlytasker.common.fx.FxRateService fxRateService;
    @Mock private UserRepository userRepository;
    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private ClientRepository clientRepository;
    @Mock private NotificationRepository notificationRepository;
    /** F12 Giai đoạn C: TaskServiceImpl gửi thư qua cổng gác preference, không gọi EmailService thẳng. */
    @Mock private NotificationEmailGate notificationEmailGate;
    @Mock private EmailService emailService;
    @Mock private RateLimitService rateLimitService;
    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private MonthlyRankQuery monthlyRankQuery;
    @Mock private TaskTransitionGuard taskTransitionGuard;

    // F17 F: TaskServiceImpl giờ gọi EntitlementsService trên MỌI đường ghi — thiếu mock này thì @InjectMocks để field null và NPE.
    @Mock private xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    // Spec v2 §14: mọi đường đổi status của TaskServiceImpl ghi lịch sử qua recorder — thiếu mock này thì @InjectMocks để field null và NPE.
    @Mock private xyz.hustlytasker.task.util.TaskStatusRecorder taskStatusRecorder;

    @InjectMocks
    private TaskServiceImpl taskService;

    @BeforeEach
    void setUp() {
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().name("Tháng 8/2026").profileId("p-1").status(WorkspaceStatus.ACTIVE).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(ADMIN_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(ADMIN_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.ADMIN).build()));
        // A3: FSM permissive — guard thật nằm ở ensureCallerAllowed, canTransition luôn true.
        when(taskTransitionGuard.canTransition(any(), any())).thenReturn(true);
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
    }

    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 10, 20, 17, 0);

    private void givenTask(String currentStatus, String assigneeId) {
        givenTask(currentStatus, assigneeId, false);
    }

    private void givenTask(String currentStatus, String assigneeId, boolean archived) {
        Task task = Task.builder()
                .id(TASK_ID)
                .workspaceId(WORKSPACE_ID)
                .status(currentStatus)
                .assigneeId(assigneeId)
                .deadline(DEADLINE)
                .isArchived(archived)
                .version(3)
                .build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
    }

    private LocalDateTime deadlineWrittenBy(String requestedStatus) {
        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(requestedStatus)
                .version(3)
                .productLink("https://drive.example/cut")
                .build());

        ArgumentCaptor<LocalDateTime> written = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(taskRepository).casUpdateStatus(anyString(), anyString(), written.capture(), anyBoolean(), any(), anyInt());
        return written.getValue();
    }

    private ErrorCode refusalOf(String requestedStatus) {
        AppException e = assertThrows(AppException.class, () -> taskService.updateTaskStatus(ADMIN_ID, TASK_ID,
                UpdateTaskStatusRequest.builder().status(requestedStatus).version(3).build()));
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
        return e.getErrorCode();
    }

    private String statusWrittenBy(String requestedStatus) {
        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(requestedStatus)
                .version(3)
                .build());

        ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        verify(taskRepository).casUpdateStatus(anyString(), written.capture(), any(), anyBoolean(), any(), anyInt());
        return written.getValue();
    }

    @Test
    void waitingForAssignOnAnAssignedTaskIsDerivedBackToAssigned() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "editor-1");

        assertEquals(TaskStatusCatalog.ASSIGNED, statusWrittenBy(TaskStatusCatalog.WAITING_FOR_ASSIGN),
                "task còn assignee không được rơi về \"Đang đợi giao\" — thu hồi là việc của C2");
    }

    @Test
    void assignedOnAnUnassignedTaskIsDerivedBackToWaiting() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, null);

        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, statusWrittenBy(TaskStatusCatalog.ASSIGNED),
                "task trống không được mang status \"Nhận task\" — giao task là việc của C1");
    }

    @Test
    void legacyAssignedStatusIsNeverWrittenBack() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "editor-1");

        assertEquals(TaskStatusCatalog.ASSIGNED, statusWrittenBy(TaskStatusCatalog.ASSIGNED_LEGACY),
                "\"Đã nhận task\" đọc được nhưng không được ghi mới (Phát hiện #1)");
    }

    @Test
    void statusesNotCoupledToAssigneePassThroughUntouched() {
        // Chỉ 3 status ràng buộc assignee bị derive — mọi status khác caller tự chọn đích thật sự.
        givenTask(TaskStatusCatalog.ASSIGNED, "editor-1");

        assertEquals(TaskStatusCatalog.IN_PROGRESS, statusWrittenBy(TaskStatusCatalog.IN_PROGRESS));
    }

    @Test
    void cancellingStillArchivesAndKeepsItsOwnStatus() {
        // Bất biến E2 không bị bước derive làm hỏng: "Đã huỷ" không thuộc ASSIGNMENT_COUPLED.
        givenTask(TaskStatusCatalog.IN_PROGRESS, "editor-1");

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.CANCELLED)
                .version(3)
                .build());

        ArgumentCaptor<String> status = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Boolean> archived = ArgumentCaptor.forClass(Boolean.class);
        verify(taskRepository).casUpdateStatus(anyString(), status.capture(), any(), archived.capture(), any(), anyInt());
        assertEquals(TaskStatusCatalog.CANCELLED, status.getValue());
        assertEquals(true, archived.getValue());
    }
    // ============================================================ Spec v2 R3' / R4 / R9 (W1-B)

    @Test
    void movingToRevisionKeepsTheDeadline_R3prime_AC12() {
        // Replaces the old behaviour (D2/RV: entering Revision cleared the deadline) on the menu/drag path - bulk and MCP
        // go through this same method.
        givenTask(TaskStatusCatalog.IN_PROGRESS, "editor-1");

        assertEquals(DEADLINE, deadlineWrittenBy(TaskStatusCatalog.REVISION));
    }

    @Test
    void submittingToInternalReviewKeepsTheDeadline_AC22() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "editor-1");

        assertEquals(DEADLINE, deadlineWrittenBy(TaskStatusCatalog.REVIEW_A2));
    }

    @Test
    void completingClearsTheDeadline_R3prime_AC16() {
        givenTask(TaskStatusCatalog.REVIEW_A5, "editor-1");

        assertNull(deadlineWrittenBy(TaskStatusCatalog.COMPLETED));
    }

    @Test
    void anUnassignedTaskCannotMoveToAWorkingStatus_R4() {
        givenTask(TaskStatusCatalog.WAITING_FOR_ASSIGN, null);

        assertEquals(ErrorCode.TASK_ASSIGNEE_REQUIRED, refusalOf(TaskStatusCatalog.IN_PROGRESS));
    }

    @Test
    void anUnassignedTaskCannotMoveIntoReviewOrCompletion_R4() {
        for (String target : java.util.List.of(TaskStatusCatalog.REVISION, TaskStatusCatalog.REVIEW_A2,
                TaskStatusCatalog.REVIEW_A5, TaskStatusCatalog.OVERDUE, TaskStatusCatalog.COMPLETED)) {
            org.mockito.Mockito.clearInvocations(taskRepository);
            givenTask(TaskStatusCatalog.WAITING_FOR_ASSIGN, null);
            assertEquals(ErrorCode.TASK_ASSIGNEE_REQUIRED, refusalOf(target), target);
        }
    }

    @Test
    void anUnassignedTaskCanStillBeCancelled_R4() {
        givenTask(TaskStatusCatalog.WAITING_FOR_ASSIGN, null);

        assertEquals(TaskStatusCatalog.CANCELLED, statusWrittenBy(TaskStatusCatalog.CANCELLED));
    }

    @Test
    void aCancelledTaskCannotJumpIntoReview_R9() {
        for (String target : TaskStatusCatalog.REVIEW_GROUP) {
            org.mockito.Mockito.clearInvocations(taskRepository);
            givenTask(TaskStatusCatalog.CANCELLED, "editor-1", true);
            assertEquals(ErrorCode.TASK_ARCHIVED, refusalOf(target), target);
        }
    }

    @Test
    void anAdminMayStillReopenACancelledTaskIntoProduction_R1() {
        // R1: only an admin, by hand, reopens a closed task - back to production is fine (and unarchives); into the review
        // loop is not (R9).
        givenTask(TaskStatusCatalog.CANCELLED, "editor-1", true);

        assertEquals(TaskStatusCatalog.IN_PROGRESS, statusWrittenBy(TaskStatusCatalog.IN_PROGRESS));
    }

    @Test
    void unassigningClearsTheDeadlineThroughCasUnassign_R3prime() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "editor-1");
        when(taskRepository.casUnassign(anyString(), anyString(), any(), anyInt())).thenReturn(1);

        taskService.unassignTask(ADMIN_ID, TASK_ID, 3);

        // casUnassign writes deadline = null with the assignee (see TaskRepository); casAssign is no longer the unassign path.
        verify(taskRepository).casUnassign(TASK_ID, TaskStatusCatalog.WAITING_FOR_ASSIGN,
                xyz.hustlytasker.task.entity.ClaimSource.ADMIN, 3);
        verify(taskRepository, never()).casAssign(anyString(), any(), anyString(), any(), any(), any(), anyInt());
    }

    @Test
    void aCancelledTaskCannotBeUnassigned_keepsItsEditorForRestore() {
        givenTask(TaskStatusCatalog.CANCELLED, "editor-1", true);

        AppException e = assertThrows(AppException.class, () -> taskService.unassignTask(ADMIN_ID, TASK_ID, 3));

        assertEquals(ErrorCode.TASK_ARCHIVED, e.getErrorCode());
        verify(taskRepository, never()).casUnassign(anyString(), anyString(), any(), anyInt());
    }

    @Test
    void aCancelledTaskCannotBeAssigned() {
        givenTask(TaskStatusCatalog.CANCELLED, "editor-1", true);

        AppException e = assertThrows(AppException.class, () -> taskService.assignTask(ADMIN_ID, TASK_ID,
                AssignTaskRequest.builder().assigneeId("editor-2").version(3).build()));

        assertEquals(ErrorCode.TASK_ARCHIVED, e.getErrorCode());
        verify(taskRepository, never()).casAssign(anyString(), any(), anyString(), any(), any(), any(), anyInt());
    }
}
