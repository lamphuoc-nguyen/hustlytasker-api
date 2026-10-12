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
 * D1 bước 4 (message #16, "editor nộp productLink — isUserDelivery"). Trước bản vá này không có
 * đường nào set được `productLink`, nên transition Đang thực hiện → Revision "chạy" được nhưng
 * không mang theo gì cho admin duyệt — đúng dạng lỗi checklist tick ☑ nhưng code không làm được
 * việc nó mô tả. Test này pin: bắt buộc đúng 1 transition, optional ở mọi transition khác, và
 * giữ nguyên productLink cũ khi request không gửi field này.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskDeliveryTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String EDITOR_ID = "editor-1";
    private static final String TASK_ID = "task-1";
    private static final String LINK = "https://drive.example.com/render-v3";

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
    // Spec v2 W4: updateTaskStatus reads T4 for an editor's move — an @InjectMocks field left null would NPE there.
    @Mock private xyz.hustlytasker.tenant.service.AutomationSwitches automationSwitches;
    // W2/W4: every single-task write response passes through the C3-aware overdue flags — identity here.
    @org.mockito.Mock private xyz.hustlytasker.task.util.TaskDeadlineFlags taskDeadlineFlags;
    // W4 (§9.4/R5): an admin's manual move into A5–A7 asks the review module for a live client link — none by default.
    @org.mockito.Mock private xyz.hustlytasker.task.util.ClientLinkLookup clientLinkLookup;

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
                Workspace.builder().name("Tháng 8/2026").profileId("p-1").status(WorkspaceStatus.ACTIVE).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(EDITOR_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(EDITOR_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.MEMBER).build()));
        when(taskTransitionGuard.canTransition(any(), any())).thenReturn(true);
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
    }

    private void givenTask(String status, String existingProductLink) {
        Task task = Task.builder()
                .id(TASK_ID).title("Dựng video A").workspaceId(WORKSPACE_ID)
                .status(status).assigneeId(EDITOR_ID).productLink(existingProductLink)
                .isArchived(false).version(2).build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
    }

    private String submitDelivery(String productLink) {
        taskService.updateTaskStatus(EDITOR_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.REVISION)
                .productLink(productLink)
                .version(2)
                .build());

        ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        verify(taskRepository).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), written.capture(), anyInt());
        return written.getValue();
    }

    @Test
    void deliveringWithALinkPersistsIt() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, null);

        assertEquals(LINK, submitDelivery(LINK));
    }

    @Test
    void deliveringWithoutALinkIsRejected() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, null);

        AppException ex = assertThrows(AppException.class, () -> submitDelivery(null));

        assertEquals(ErrorCode.TASK_PRODUCT_LINK_REQUIRED, ex.getErrorCode());
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
    }

    @Test
    void deliveringWithABlankLinkIsAlsoRejected() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, null);

        AppException ex = assertThrows(AppException.class, () -> submitDelivery("   "));

        assertEquals(ErrorCode.TASK_PRODUCT_LINK_REQUIRED, ex.getErrorCode());
    }

    @Test
    void aTransitionThatIsNotTheDeliveryOneDoesNotRequireALink() {
        // Chỉ đúng transition Đang thực hiện → Revision bị bắt buộc. Admin resume (Revision → Đang
        // thực hiện) hay bất kỳ status khác không đụng tới productLink.
        givenTask(TaskStatusCatalog.REVISION, LINK);
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("admin-1", WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId("admin-1").workspaceId(WORKSPACE_ID).role(WorkspaceRole.ADMIN).build()));

        taskService.updateTaskStatus("admin-1", TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.IN_PROGRESS)
                .version(2)
                .build());

        ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        verify(taskRepository).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), written.capture(), anyInt());
        assertEquals(LINK, written.getValue(), "productLink cũ phải được giữ nguyên, không bị xoá");
    }

    @Test
    void notProvidingALinkOnAnUnrelatedChangeKeepsTheExistingOne() {
        givenTask(TaskStatusCatalog.ASSIGNED, LINK);

        taskService.updateTaskStatus(EDITOR_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.IN_PROGRESS)
                .version(2)
                .build());

        ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        verify(taskRepository).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), written.capture(), anyInt());
        assertEquals(LINK, written.getValue());
    }
}
