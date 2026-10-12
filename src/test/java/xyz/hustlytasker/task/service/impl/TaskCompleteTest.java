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
    // Spec v2 W4: updateTaskStatus reads T4 for an editor's move — an @InjectMocks field left null would NPE there.
    @Mock private xyz.hustlytasker.tenant.service.AutomationSwitches automationSwitches;
    // VX-E18: agency notification defaults — none switched off, as for an agency that never opened the matrix.
    @Mock private xyz.hustlytasker.notification.service.AgencyNotificationDefaults agencyNotificationDefaults;
    // W2/W4: every single-task write response passes through the C3-aware overdue flags — identity here.
    @org.mockito.Mock private xyz.hustlytasker.task.util.TaskDeadlineFlags taskDeadlineFlags;
    // W4 (§9.4/R5): an admin's manual move into A5–A7 asks the review module for a live client link — none by default.
    @org.mockito.Mock private xyz.hustlytasker.task.util.ClientLinkLookup clientLinkLookup;

    @InjectMocks
    private TaskServiceImpl taskService;

    // W5-A (§11, 11-11): the completion notice + wage email goes through the ONE staff-notice path, after commit. The real
    // path up to the after-commit hand-off, so 11-G1/11-G2 apply as in production.
    private final xyz.hustlytasker.notification.StaffNoticeCapture notices = new xyz.hustlytasker.notification.StaffNoticeCapture();
    @Mock private xyz.hustlytasker.task.util.TaskManagerResolver taskManagerResolver;
    @Mock private xyz.hustlytasker.task.repository.TaskStatusHistoryRepository taskStatusHistoryRepository;
    @Mock private org.springframework.context.ApplicationEventPublisher eventPublisher;

    @org.junit.jupiter.api.BeforeEach
    void deadlineFlagsPassThrough() {
        org.mockito.Mockito.lenient().when(taskDeadlineFlags.apply(org.mockito.ArgumentMatchers.any(
                xyz.hustlytasker.task.dto.response.TaskResponse.class))).thenAnswer(inv -> inv.getArgument(0));
    }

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

        org.springframework.test.util.ReflectionTestUtils.setField(taskService, "taskStatusNotices", notices.taskStatusNotices(
                taskManagerResolver, taskStatusHistoryRepository, userRepository, eventPublisher, java.time.Clock.systemUTC()));
        org.springframework.test.util.ReflectionTestUtils.setField(taskService, "taskStaffNotifier", notices.taskStaffNotifier());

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

    /**
     * 11-11 (W5-A, replaces the Vietnamese sendTaskCompletedEmail template): the editor's "Congratulations" carries the
     * wage, in-app + email (through the email gate after commit), with the task to open; the agency's "Task completed" row
     * decides each channel. The completing admin is the actor and is not told (11-G1).
     */
    @Test
    void completingSendsTheEditorTheirWage() {
        givenTransition(TaskStatusCatalog.REVISION, TaskStatusCatalog.COMPLETED, EDITOR_ID);

        complete();

        java.util.List<xyz.hustlytasker.notification.service.StaffNotice> sent = notices.delivered();
        assertEquals(1, sent.size());
        xyz.hustlytasker.notification.service.StaffNotice notice = sent.get(0);
        assertEquals(EDITOR_ID, notice.userId());
        assertEquals(xyz.hustlytasker.task.util.TaskStatusNotices.TITLE_COMPLETED, notice.title());
        assertTrue(notice.body().contains("Your wage for this task: 800,000 VND."), notice.body());
        assertTrue(notice.body().startsWith("Congratulations! \"Dựng video A\" in Tháng 8/2026"), notice.body());
        assertTrue(notice.email(), "11-11: the wage goes by email too");
        assertEquals(TASK_ID, notice.taskId());
        assertEquals(ADMIN_ID, notice.actorId());
        assertEquals(xyz.hustlytasker.notification.service.AgencyNotificationEvent.TASK_COMPLETED, notice.matrixEvent());
        verify(emailService, never()).sendTaskCompletedEmail(anyString(), anyString(), anyString(), any());
    }

    /** 11-G1: an admin completing a task assigned to themselves is the actor — nobody is told about it. */
    @Test
    void anAdminCompletingTheirOwnTaskIsNotToldAboutIt_11G1() {
        givenTransition(TaskStatusCatalog.REVISION, TaskStatusCatalog.COMPLETED, ADMIN_ID);

        complete();

        assertTrue(notices.delivered().isEmpty(), notices.delivered().toString());
    }

    /** W5-A: the completion is published once for the client's "Completed" message — with whether the client ever saw it. */
    @Test
    void completingPublishesTheTaskCompletedEvent() {
        givenTransition(TaskStatusCatalog.REVISION, TaskStatusCatalog.COMPLETED, EDITOR_ID);
        when(taskStatusHistoryRepository.existsByTaskIdAndToStatus(TASK_ID, TaskStatusCatalog.REVIEW_A5)).thenReturn(true);

        complete();

        org.mockito.ArgumentCaptor<Object> events = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, org.mockito.Mockito.atLeastOnce()).publishEvent(events.capture());
        java.util.List<xyz.hustlytasker.task.event.TaskCompletedEvent> completed = events.getAllValues().stream()
                .filter(xyz.hustlytasker.task.event.TaskCompletedEvent.class::isInstance)
                .map(xyz.hustlytasker.task.event.TaskCompletedEvent.class::cast).toList();
        assertEquals(1, completed.size(), "one event per completion");
        xyz.hustlytasker.task.event.TaskCompletedEvent event = completed.get(0);
        assertEquals(TASK_ID, event.taskId());
        assertEquals(TaskStatusCatalog.REVISION, event.fromStatus());
        assertEquals(EDITOR_ID, event.assigneeId());
        assertEquals(ADMIN_ID, event.actorUserId());
        assertTrue(event.exposedToClient(), "a move into A5 is on its history");
        assertEquals(xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger.MANUAL, event.trigger());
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
        // W5-A (11-G3): the notice is built and queued after the move; a failure there is logged and never reaches the
        // completion — the audit line and the response stand.
        xyz.hustlytasker.task.util.TaskStatusNotices broken = org.mockito.Mockito.mock(xyz.hustlytasker.task.util.TaskStatusNotices.class);
        when(broken.completed(any(), any(), any(), any())).thenThrow(new RuntimeException("notification store down"));
        org.springframework.test.util.ReflectionTestUtils.setField(taskService, "taskStatusNotices", broken);

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(this::complete);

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
        assertTrue(notices.delivered().isEmpty(), "nothing was completed, so nobody is told");
        assertTrue(!auditLines().contains("event=TASK_COMPLETED"), "nothing was completed, so nothing is audited");
    }

    @Test
    void anOrdinaryStatusChangeSendsNoCompletionMail() {
        givenTransition(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.IN_PROGRESS, EDITOR_ID);

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.IN_PROGRESS)
                .version(4)
                .build());

        // The editor hears the move (in-app, no email) — not a completion.
        assertTrue(notices.delivered().stream().noneMatch(n -> n.email()), notices.delivered().toString());
        assertTrue(notices.delivered().stream().noneMatch(n ->
                xyz.hustlytasker.task.util.TaskStatusNotices.TITLE_COMPLETED.equals(n.title())));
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
