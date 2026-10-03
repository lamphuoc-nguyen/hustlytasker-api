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
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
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

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * F04-12 (một phần còn mở) — {@code UpdateTaskStatusRequest.notes} trước bản vá này không được đọc
 * ở đâu cả: admin gõ feedback lúc trả task về "Đang thực hiện" (edge17) nhưng editor không bao giờ
 * thấy nội dung đó. Vá bằng cách gắn {@code notes} vào cuối body của notification ở D1, áp cho MỌI
 * nhánh chứ không riêng nhánh "admin resume" — notes có thể đi kèm bất kỳ lần đổi status nào.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskStatusNotesTest {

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
        when(taskTransitionGuard.canTransition(any(), any())).thenReturn(true);
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
    }

    /** edge17: Revision -> Đang thực hiện do admin trả task kèm feedback. */
    private void givenAdminResumeAfterFeedback() {
        Task before = Task.builder().id(TASK_ID).title("Dựng video A").workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.REVISION).assigneeId(EDITOR_ID).assignedById(ADMIN_ID)
                .isArchived(false).version(2).build();
        Task after = Task.builder().id(TASK_ID).title("Dựng video A").workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.IN_PROGRESS).assigneeId(EDITOR_ID).assignedById(ADMIN_ID)
                .isArchived(false).version(3).build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(before), Optional.of(after));
    }

    private Notification savedNotification() {
        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void adminFeedbackNotesReachTheEditorThroughTheNotificationBody() {
        givenAdminResumeAfterFeedback();

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.IN_PROGRESS)
                .notes("Sửa lại đoạn intro, âm thanh bị rè")
                .version(2)
                .build());

        assertTrue(savedNotification().getBody().contains("Sửa lại đoạn intro, âm thanh bị rè"),
                "notes của admin phải xuất hiện trong notification, không được lặng lẽ bỏ qua (F04-12)");
    }

    @Test
    void blankNotesAddNoTrailingNoiseToTheNotificationBody() {
        givenAdminResumeAfterFeedback();

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.IN_PROGRESS)
                .notes("   ")
                .version(2)
                .build());

        assertFalse(savedNotification().getBody().contains("Ghi chú:"),
                "notes rỗng/toàn khoảng trắng không được in ra \"Ghi chú:\" suông");
    }

    @Test
    void missingNotesLeavesTheNotificationBodyUnchanged() {
        givenAdminResumeAfterFeedback();

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.IN_PROGRESS)
                .version(2)
                .build());

        assertFalse(savedNotification().getBody().contains("Ghi chú:"));
    }
}
