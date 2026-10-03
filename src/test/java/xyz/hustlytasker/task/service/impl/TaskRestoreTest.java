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
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * E3 — khôi phục task đã huỷ (edge25/edge26).
 *
 * <p>E3 là endpoint riêng chứ không phải một lần gọi `PATCH /status`, theo nguyên tắc chốt ở Bước 8:
 * trạng thái đích ở đây do assignee quyết định chứ caller không tự chọn được, và có điều kiện tiên
 * quyết (nguồn phải là `Đã huỷ`). Test này pin cả 2 nhánh C4, điều kiện tiên quyết, và cái dễ quên
 * nhất — bỏ cờ `isArchived` mà E2 đã bật.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskRestoreTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String TASK_ID = "task-1";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 8, 1, 10, 0);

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
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
    }

    private void givenTask(String status, String assigneeId) {
        Task task = Task.builder()
                .id(TASK_ID)
                .title("Dựng video A")
                .workspaceId(WORKSPACE_ID)
                .status(status)
                .assigneeId(assigneeId)
                .deadline(DEADLINE)
                .isArchived(TaskStatusCatalog.CANCELLED.equals(status))
                .version(7)
                .build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
    }

    @Test
    void restoringATaskThatStillHasAnAssigneeGoesBackToAssigned() {
        givenTask(TaskStatusCatalog.CANCELLED, "editor-1");

        taskService.restoreCancelledTask(ADMIN_ID, TASK_ID, 7);

        ArgumentCaptor<String> status = ArgumentCaptor.forClass(String.class);
        verify(taskRepository).casUpdateStatus(anyString(), status.capture(), any(), anyBoolean(), any(), anyInt());
        assertEquals(TaskStatusCatalog.ASSIGNED, status.getValue(), "edge25 — còn assignee ⇒ Nhận task");
    }

    @Test
    void restoringAnUnassignedTaskGoesBackToWaiting() {
        givenTask(TaskStatusCatalog.CANCELLED, null);

        taskService.restoreCancelledTask(ADMIN_ID, TASK_ID, 7);

        ArgumentCaptor<String> status = ArgumentCaptor.forClass(String.class);
        verify(taskRepository).casUpdateStatus(anyString(), status.capture(), any(), anyBoolean(), any(), anyInt());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, status.getValue(), "edge26 — không assignee ⇒ Đang đợi giao");
    }

    @Test
    void restoringClearsTheArchivedFlagSetByCancel() {
        // Nghịch đảo bất biến E2. Quên bước này thì task sống lại nhưng vô hình với mọi danh sách B4.
        givenTask(TaskStatusCatalog.CANCELLED, "editor-1");

        taskService.restoreCancelledTask(ADMIN_ID, TASK_ID, 7);

        ArgumentCaptor<Boolean> archived = ArgumentCaptor.forClass(Boolean.class);
        verify(taskRepository).casUpdateStatus(anyString(), anyString(), any(), archived.capture(), any(), anyInt());
        assertEquals(false, archived.getValue());
    }

    @Test
    void restoringKeepsTheDeadline() {
        // D2 chỉ null hoá deadline cho Revision/Hoàn tất; 2 status khôi phục đều không thuộc
        // OVERDUE_ELIGIBLE nên deadline quá khứ cũng không bị cron E5 đánh "Quá hạn" ngay sau đó.
        givenTask(TaskStatusCatalog.CANCELLED, "editor-1");

        taskService.restoreCancelledTask(ADMIN_ID, TASK_ID, 7);

        ArgumentCaptor<LocalDateTime> deadline = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(taskRepository).casUpdateStatus(anyString(), anyString(), deadline.capture(), anyBoolean(), any(), anyInt());
        assertEquals(DEADLINE, deadline.getValue());
    }

    @Test
    void restoringATaskThatIsNotCancelledIsRejected() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "editor-1");

        AppException ex = assertThrows(AppException.class,
                () -> taskService.restoreCancelledTask(ADMIN_ID, TASK_ID, 7));

        assertEquals(ErrorCode.TASK_NOT_CANCELLED, ex.getErrorCode());
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
    }

    @Test
    void staleVersionIsRejectedWithVersionConflict() {
        givenTask(TaskStatusCatalog.CANCELLED, "editor-1");
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(0);

        AppException ex = assertThrows(AppException.class,
                () -> taskService.restoreCancelledTask(ADMIN_ID, TASK_ID, 3));

        assertEquals(ErrorCode.TASK_VERSION_CONFLICT, ex.getErrorCode());
    }

    @Test
    void aMemberCannotRestore() {
        givenTask(TaskStatusCatalog.CANCELLED, "editor-1");
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("editor-1", WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId("editor-1").workspaceId(WORKSPACE_ID).role(WorkspaceRole.MEMBER).build()));

        AppException ex = assertThrows(AppException.class,
                () -> taskService.restoreCancelledTask("editor-1", TASK_ID, 7));

        assertEquals(ErrorCode.TASK_ACCESS_DENIED, ex.getErrorCode());
    }

    @Test
    void anOutsiderGetsTheSameAnswerAsForAMissingTask() {
        // G3: task có thật của workspace khác phải không phân biệt được với taskId bịa.
        givenTask(TaskStatusCatalog.CANCELLED, "editor-1");
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("outsider", WORKSPACE_ID)).thenReturn(Optional.empty());

        AppException outsider = assertThrows(AppException.class,
                () -> taskService.restoreCancelledTask("outsider", TASK_ID, 7));

        when(taskRepository.findById("does-not-exist")).thenReturn(Optional.empty());
        AppException missing = assertThrows(AppException.class,
                () -> taskService.restoreCancelledTask("outsider", "does-not-exist", 7));

        assertEquals(ErrorCode.TASK_NOT_FOUND, outsider.getErrorCode());
        assertEquals(missing.getErrorCode(), outsider.getErrorCode());
    }

    @Test
    void theAssigneeIsNotifiedButAnUnassignedRestoreNotifiesNobody() {
        givenTask(TaskStatusCatalog.CANCELLED, null);
        taskService.restoreCancelledTask(ADMIN_ID, TASK_ID, 7);
        verify(notificationRepository, never()).save(any(Notification.class));

        givenTask(TaskStatusCatalog.CANCELLED, "editor-1");
        taskService.restoreCancelledTask(ADMIN_ID, TASK_ID, 7);
        verify(notificationRepository).save(any(Notification.class));
    }
}
