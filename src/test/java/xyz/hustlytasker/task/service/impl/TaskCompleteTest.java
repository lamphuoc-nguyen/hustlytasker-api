package xyz.hustlytasker.task.service.impl;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.slf4j.LoggerFactory;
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
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * E1 hoàn tất (message #54-59). E1 cố ý KHÔNG có endpoint riêng — caller tự chọn đích `Hoàn tất`
 * thật và guard terminal đã có sẵn, nên nó ở lại D1 và chỉ thiếu 2 side effect: email kèm `wageVND`
 * cho editor (#57) và audit `task.completed` (#58).
 *
 * <p>Audit được assert bằng một `ListAppender` gắn vào chính logger `AUTH_AUDIT` — nếu chỉ verify
 * mock thì không chứng minh được điều quan trọng nhất: dòng audit KHÔNG nằm trong khối
 * fire-and-forget đang nuốt exception của phần notification/email.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskCompleteTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String EDITOR_ID = "editor-1";
    private static final String TASK_ID = "task-1";
    private static final BigDecimal WAGE = new BigDecimal("800000");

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
    // VX-E18: agency notification defaults — none switched off, as for an agency that never opened the matrix.
    @Mock private xyz.hustlytasker.notification.service.AgencyNotificationDefaults agencyNotificationDefaults;

    @InjectMocks
    private TaskServiceImpl taskService;

    private ch.qos.logback.classic.Logger auditLogger;
    private ListAppender<ILoggingEvent> auditAppender;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.when(agencyNotificationDefaults.allows(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().name("Tháng 8/2026").profileId("p-1").status(WorkspaceStatus.ACTIVE).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(ADMIN_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(ADMIN_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.ADMIN).build()));
        when(taskTransitionGuard.canTransition(any(), any())).thenReturn(true);
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
        when(userRepository.findById(EDITOR_ID)).thenReturn(Optional.of(
                User.builder().id(EDITOR_ID).email("editor@hustlytasker.xyz").build()));
        when(notificationRepository.saveAndFlush(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));
        // Cổng email của F12 thay bằng bản tối giản làm ĐÚNG việc bản thật làm với preference mặc định:
        // resolve userId → User.email rồi gọi callback. Giữ nguyên nguồn địa chỉ (userRepository) thay vì
        // hằng số, để test này vẫn hỏng nếu ai đó đổi chỗ lấy email. Luật GÁC (tắt email, digest, giờ im
        // lặng) là việc của test F12 Giai đoạn D, không phải của file này.
        when(notificationEmailGate.maybeSend(any(Notification.class), any())).thenAnswer(inv -> {
            Notification n = inv.getArgument(0);
            java.util.function.Consumer<String> sender = inv.getArgument(1);
            java.util.Optional<String> email = userRepository.findById(n.getUserId()).map(User::getEmail);
            email.ifPresent(sender::accept);
            return email.isPresent();
        });

        auditLogger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("AUTH_AUDIT");
        auditAppender = new ListAppender<>();
        auditAppender.start();
        auditLogger.addAppender(auditAppender);
    }

    @AfterEach
    void tearDown() {
        auditLogger.detachAppender(auditAppender);
    }

    /** Task trước khi đổi + task sau khi đổi (CAS + clearAutomatically ⇒ service đọc lại instance mới). */
    private void givenTransition(String from, String to, String assigneeId) {
        Task before = Task.builder().id(TASK_ID).title("Dựng video A").workspaceId(WORKSPACE_ID)
                .status(from).assigneeId(assigneeId).assignedById(ADMIN_ID)
                .wageVND(WAGE).isArchived(false).version(4).build();
        Task after = Task.builder().id(TASK_ID).title("Dựng video A").workspaceId(WORKSPACE_ID)
                .status(to).assigneeId(assigneeId).assignedById(ADMIN_ID)
                .wageVND(WAGE).isArchived(false).version(5).build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(before), Optional.of(after));
    }

    private void complete() {
        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.COMPLETED)
                .version(4)
                .build());
    }

    private String auditLines() {
        return auditAppender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
    }

    @Test
    void completingSendsTheEditorTheirWage() {
        givenTransition(TaskStatusCatalog.REVISION, TaskStatusCatalog.COMPLETED, EDITOR_ID);

        complete();

        verify(emailService).sendTaskCompletedEmail(
                eq("editor@hustlytasker.xyz"), eq("Dựng video A"), eq("Tháng 8/2026"), eq(WAGE));
    }

    @Test
    void completingWritesTheAuditLine() {
        givenTransition(TaskStatusCatalog.REVISION, TaskStatusCatalog.COMPLETED, EDITOR_ID);

        complete();

        String audit = auditLines();
        assertTrue(audit.contains("event=TASK_COMPLETED"), "thiếu dòng audit hoàn tất, thực tế: " + audit);
        assertTrue(audit.contains("taskId=" + TASK_ID), audit);
        assertTrue(audit.contains("userId=" + ADMIN_ID), audit);
        assertTrue(audit.contains("wageVND=" + WAGE.toPlainString()), audit);
    }

    @Test
    void auditSurvivesAFailingNotificationSave() {
        // Điểm chính của việc đặt audit NGOÀI khối fire-and-forget: Redis/DB notification hỏng thì
        // vẫn phải còn dấu vết kiểm toán cho mốc tính lương.
        givenTransition(TaskStatusCatalog.REVISION, TaskStatusCatalog.COMPLETED, EDITOR_ID);
        // saveAndFlush, không phải save: F12 Giai đoạn C đổi nhánh COMPLETED sang saveAndFlush (cổng
        // email chạy một câu UPDATE theo id nên dòng phải có mặt trong DB). Để nguyên `save` ở đây thì
        // stub không còn khớp lời gọi nào, không có exception nào được ném, và test này xanh MÀ KHÔNG
        // còn kiểm gì cả — đúng loại hỏng âm thầm nó sinh ra để bắt.
        when(notificationRepository.saveAndFlush(any())).thenThrow(new RuntimeException("notification store down"));

        complete();

        assertTrue(auditLines().contains("event=TASK_COMPLETED"),
                "audit bị mất khi notification lỗi — nghĩa là nó đang nằm trong khối nuốt exception");
    }

    /**
     * Spec v2 R4 (W1-B, replaces "completingAnUnassignedTaskEmailsNobody"): a task with no editor is in the queue, and
     * completing it would lock pay for nobody — it is refused before anything is written, so no mail and no audit line.
     */
    @Test
    void completingAnUnassignedTaskIsRefused_R4() {
        givenTransition(TaskStatusCatalog.REVISION, TaskStatusCatalog.COMPLETED, null);

        xyz.hustlytasker.common.exception.AppException e =
                org.junit.jupiter.api.Assertions.assertThrows(xyz.hustlytasker.common.exception.AppException.class, this::complete);

        assertEquals(xyz.hustlytasker.common.exception.ErrorCode.TASK_ASSIGNEE_REQUIRED, e.getErrorCode());
        verify(emailService, never()).sendTaskCompletedEmail(anyString(), anyString(), anyString(), any());
        assertTrue(!auditLines().contains("event=TASK_COMPLETED"), "nothing was completed, so nothing is audited");
    }

    @Test
    void anOrdinaryStatusChangeSendsNoCompletionMail() {
        givenTransition(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.IN_PROGRESS, EDITOR_ID);

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.IN_PROGRESS)
                .version(4)
                .build());

        verify(emailService, never()).sendTaskCompletedEmail(anyString(), anyString(), anyString(), any());
        assertEquals("", auditLines().trim(), "chỉ E1 mới ghi audit ở đường D1");
    }

    @Test
    void reCompletingAnAlreadyCompletedTaskDoesNotDoubleAudit() {
        // Set trùng status không phải là "chuyển sang Hoàn tất" — không được đẻ thêm mốc payroll.
        givenTransition(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.COMPLETED, EDITOR_ID);

        complete();

        assertEquals("", auditLines().trim());
    }
}
