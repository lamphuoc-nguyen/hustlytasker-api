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
import xyz.hustlytasker.availability.service.AvailabilityCheckerService;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.task.dto.request.AssignTaskRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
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

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * F04-12 (nửa audit còn lại) — B1/B2/C1/C2/E2 không có dòng audit nào trong khi F02/F03 log mọi thay
 * đổi vòng đời; chỉ E1/E3 có (§7.5/§7.6 HISTORY_CODE_REVIEWS). Vá bằng cùng logger {@code AUTH_AUDIT}
 * và cùng nguyên tắc E1 đã đặt ra: dòng audit đứng NGOÀI mọi khối fire-and-forget, ghi ngay sau khi
 * CAS/`save` xác nhận thành công.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskAuditLogTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String EDITOR_ID = "editor-1";
    private static final String OTHER_EDITOR_ID = "editor-2";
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
    // P1 thêm cạnh `task -> availability` (TaskServiceImpl:118/416/560). Thiếu mock này thì
    // @InjectMocks để field null và `assignTask` ném NPE — không phải một mệnh đề của test này.
    @Mock private AvailabilityCheckerService availabilityCheckerService;
    // TaskServiceImpl:117/417/564 nay dùng Clock cho task không deadline (PROMPT_P_REMAINING.md MỤC 1)
    // thay vì LocalDateTime.now() trần — thiếu mock này thì @InjectMocks để field null và ba đường
    // gọi createTask/assignTask/createTaskBatch NPE ngay ở nhánh không-deadline.
    @Mock private Clock clock;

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
    // QA VQ-16 ([ADD-11] a): every create asks whether the creator can be the task's Manager — a null field would NPE.
    @org.mockito.Mock private xyz.hustlytasker.task.util.TaskManagerResolver taskManagerResolver;
    // Payroll period round A: every create asks for the workspace's default period — a null field would NPE.
    @org.mockito.Mock private xyz.hustlytasker.task.util.TaskPayrollPeriods taskPayrollPeriods;

    @InjectMocks
    private TaskServiceImpl taskService;

    @org.junit.jupiter.api.BeforeEach
    void deadlineFlagsPassThrough() {
        org.mockito.Mockito.lenient().when(taskDeadlineFlags.apply(org.mockito.ArgumentMatchers.any(
                xyz.hustlytasker.task.dto.response.TaskResponse.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private ch.qos.logback.classic.Logger auditLogger;
    private ListAppender<ILoggingEvent> auditAppender;

    @BeforeEach
    void setUp() {
        when(rateLimitService.isTaskCreateAllowed(anyString())).thenReturn(true);
        when(rateLimitService.isTaskCreateAllowed(anyString(), anyInt())).thenReturn(true);
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().id(WORKSPACE_ID).name("Tháng 8/2026").profileId("p-1").status(WorkspaceStatus.ACTIVE).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(ADMIN_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(ADMIN_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.ADMIN).build()));
        when(taskTransitionGuard.canTransition(any(), any())).thenReturn(true);
        // Mặc định của mock là `false`, mà `false` ở đây nghĩa là "người nhận đang bận" ⇒ assignTask
        // ném trước khi ghi được dòng audit. Test này đo AUDIT, không đo lịch rảnh/bận.
        when(availabilityCheckerService.isAvailable(anyString(), anyString(), any())).thenReturn(true);
        when(clock.instant()).thenReturn(Instant.now());
        when(clock.getZone()).thenReturn(ZoneId.systemDefault());
        when(taskRepository.save(any())).thenAnswer(invocation -> {
            Task t = invocation.getArgument(0);
            t.setId(TASK_ID);
            return t;
        });
        when(taskRepository.casAssign(anyString(), any(), anyString(), any(), any(), any(), anyInt())).thenReturn(1);
        // R3'/R4 (W1-B): thu hồi đi qua casUnassign (gỡ người nhận + xoá hạn chót trong một câu), không còn casAssign(null).
        when(taskRepository.casUnassign(anyString(), anyString(), any(), anyInt())).thenReturn(1);
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);

        auditLogger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("AUTH_AUDIT");
        auditAppender = new ListAppender<>();
        auditAppender.start();
        auditLogger.addAppender(auditAppender);
    }

    @AfterEach
    void tearDown() {
        auditLogger.detachAppender(auditAppender);
    }

    private String auditLines() {
        return auditAppender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
    }

    @Test
    void creatingATaskWritesTheAuditLine() {
        taskService.createTask(ADMIN_ID, WORKSPACE_ID, CreateTaskRequest.builder()
                .title("Dựng video A")
                .build());

        String audit = auditLines();
        assertTrue(audit.contains("event=TASK_CREATE"), audit);
        assertTrue(audit.contains("userId=" + ADMIN_ID), audit);
        assertTrue(audit.contains("workspaceId=" + WORKSPACE_ID), audit);
    }

    @Test
    void creatingABatchWritesOneSummaryLineNotOnePerRow() {
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder()
                .rows(List.of(
                        CreateTaskBatchRequest.Row.builder().title("Row A").build(),
                        CreateTaskBatchRequest.Row.builder().title("Row B").build()))
                .build());

        String audit = auditLines();
        assertTrue(audit.contains("event=TASK_BATCH_CREATE"), audit);
        assertTrue(audit.contains("count=2"), audit);
        assertEquals(1, auditAppender.list.size(), "một lượt batch phải ghi ĐÚNG một dòng audit, không phải một dòng mỗi row");
    }

    @Test
    void aBatchRowKeepsItsNoteAndCollectFilesLink() {
        taskService.createTaskBatch(ADMIN_ID, WORKSPACE_ID, CreateTaskBatchRequest.builder()
                .rows(List.of(CreateTaskBatchRequest.Row.builder().title("Row A")
                        .notesEn("<p>Cut to 30s</p>").collectFilesLink("https://drive.example.com/sample").build()))
                .build());

        org.mockito.ArgumentCaptor<Task> saved = org.mockito.ArgumentCaptor.forClass(Task.class);
        org.mockito.Mockito.verify(taskRepository).save(saved.capture());
        assertEquals("<p>Cut to 30s</p>", saved.getValue().getNotesEn());
        assertEquals("https://drive.example.com/sample", saved.getValue().getCollectFilesLink());
    }

    @Test
    void assigningATaskWritesTheAuditLine() {
        Task task = Task.builder().id(TASK_ID).workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).version(1).build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(EDITOR_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(EDITOR_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.MEMBER).build()));

        taskService.assignTask(ADMIN_ID, TASK_ID, AssignTaskRequest.builder()
                .assigneeId(EDITOR_ID)
                .version(1)
                .build());

        String audit = auditLines();
        assertTrue(audit.contains("event=TASK_ASSIGN"), audit);
        assertTrue(audit.contains("assigneeId=" + EDITOR_ID), audit);
    }

    @Test
    void unassigningATaskWritesTheAuditLine() {
        Task task = Task.builder().id(TASK_ID).workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.ASSIGNED).assigneeId(EDITOR_ID).isArchived(false).version(1).build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));

        taskService.unassignTask(ADMIN_ID, TASK_ID, 1);

        String audit = auditLines();
        assertTrue(audit.contains("event=TASK_UNASSIGN"), audit);
        assertTrue(audit.contains("previousAssigneeId=" + EDITOR_ID), audit);
    }

    @Test
    void unassigningAnAlreadyUnassignedTaskIsANoOpAndWritesNoAudit() {
        // Early-return có sẵn trong unassignTask khi task không có assignee — không có gì thay đổi
        // thì không có gì để kiểm toán.
        Task task = Task.builder().id(TASK_ID).workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).assigneeId(null).isArchived(false).version(1).build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));

        taskService.unassignTask(ADMIN_ID, TASK_ID, 1);

        assertEquals("", auditLines().trim());
    }

    @Test
    void cancellingWritesTheAuditLine() {
        Task before = Task.builder().id(TASK_ID).workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.IN_PROGRESS).assigneeId(OTHER_EDITOR_ID).isArchived(false).version(3).build();
        Task after = Task.builder().id(TASK_ID).workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.CANCELLED).assigneeId(OTHER_EDITOR_ID).isArchived(true).version(4).build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(before), Optional.of(after));

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.CANCELLED)
                .version(3)
                .build());

        String audit = auditLines();
        assertTrue(audit.contains("event=TASK_CANCEL"), audit);
        assertTrue(audit.contains("taskId=" + TASK_ID), audit);
    }

    @Test
    void reCancellingAnAlreadyCancelledTaskDoesNotDoubleAudit() {
        Task task = Task.builder().id(TASK_ID).workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.CANCELLED).isArchived(true).version(3).build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.CANCELLED)
                .version(3)
                .build());

        assertEquals("", auditLines().trim());
    }

    @Test
    void anOrdinaryStatusChangeWritesNoCancelOrCompleteAudit() {
        Task task = Task.builder().id(TASK_ID).workspaceId(WORKSPACE_ID)
                .status(TaskStatusCatalog.ASSIGNED).assigneeId(EDITOR_ID).isArchived(false).version(3).build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));

        taskService.updateTaskStatus(ADMIN_ID, TASK_ID, UpdateTaskStatusRequest.builder()
                .status(TaskStatusCatalog.IN_PROGRESS)
                .version(3)
                .build());

        assertEquals("", auditLines().trim());
    }
}
