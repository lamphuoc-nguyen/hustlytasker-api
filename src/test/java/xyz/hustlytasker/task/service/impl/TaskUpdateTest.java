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
import xyz.hustlytasker.task.dto.request.UpdateTaskRequest;
import xyz.hustlytasker.task.entity.Task;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Đường sửa thông tin task (`PATCH /tasks/{taskId}`, không đụng status/assignee).
 *
 * <p>Trọng tâm là bán biến "field null = giữ nguyên" mà chính comment của
 * {@link UpdateTaskRequest} đã ghi trước khi có bất kỳ dòng code nào thực thi nó:
 * {@code casUpdateDetails} là 1 câu SQL {@code UPDATE ... SET t.x = :x} thuần — không có ngữ nghĩa
 * partial-update ở tầng đó, nên nếu service truyền thẳng field null từ request vào, request thiếu
 * 1 field sẽ NULL HOÁ field đó trong DB thay vì giữ nguyên. Test này pin merge phải xảy ra ở service.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskUpdateTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String TASK_ID = "task-1";
    private static final LocalDateTime EXISTING_DEADLINE = LocalDateTime.of(2026, 9, 1, 0, 0);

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
    @Mock private TaskTransitionGuard taskTransitionGuard;

    // F17 F: TaskServiceImpl giờ gọi EntitlementsService trên MỌI đường ghi — thiếu mock này thì @InjectMocks để field null và NPE.
    @Mock private xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    // Spec v2 §14: mọi đường đổi status của TaskServiceImpl ghi lịch sử qua recorder — thiếu mock này thì @InjectMocks để field null và NPE.
    @Mock private xyz.hustlytasker.task.util.TaskStatusRecorder taskStatusRecorder;
    // W2/W4: every single-task write response passes through the C3-aware overdue flags — identity here.
    @org.mockito.Mock private xyz.hustlytasker.task.util.TaskDeadlineFlags taskDeadlineFlags;
    // QA VQ-16: who may be picked as the task's Manager.
    @Mock private xyz.hustlytasker.task.util.TaskManagerResolver taskManagerResolver;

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
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.of(
                Workspace.builder().name("Tháng 8/2026").profileId("p-1").status(WorkspaceStatus.ACTIVE).build()));
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(ADMIN_ID, WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(ADMIN_ID).workspaceId(WORKSPACE_ID).role(WorkspaceRole.ADMIN).build()));
    }

    private void givenTask() {
        givenTaskWithStatus(TaskStatusCatalog.IN_PROGRESS);
    }

    private void givenTaskWithStatus(String status) {
        Task task = Task.builder()
                .id(TASK_ID).title("Dựng video A").workspaceId(WORKSPACE_ID)
                .status(status)
                .deadline(EXISTING_DEADLINE)
                .type("Long form")
                .value(new BigDecimal("100"))
                .jobPriceUSD(new BigDecimal("50"))
                .wageVND(new BigDecimal("500000"))
                .exchangeRate(new BigDecimal("25300"))
                .references("ref cũ")
                .resources("resource cũ")
                .notesVi("ghi chú cũ")
                .notesEn("old note")
                .fileLink("https://old.link")
                .collectFilesLink("https://old-collect.link")
                .managerId("manager-old")
                .isArchived(false)
                .version(9)
                .build();
        when(taskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(taskRepository.casUpdateDetails(anyString(), anyString(), any(), anyString(), any(), any(), any(),
                any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(), any(Integer.class)))
                .thenReturn(1);
    }

    @Test
    void updatingOnlyTheTitleKeepsEveryOtherFieldUntouched() {
        givenTask();

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder()
                .title("Dựng video A (bản sửa)")
                .version(9)
                .build());

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<LocalDateTime> deadline = ArgumentCaptor.forClass(LocalDateTime.class);
        ArgumentCaptor<String> type = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<BigDecimal> wageVND = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<String> fileLink = ArgumentCaptor.forClass(String.class);

        verify(taskRepository).casUpdateDetails(
                anyString(), title.capture(), deadline.capture(), type.capture(),
                any(), any(), wageVND.capture(), any(), any(),
                anyString(), anyString(), anyString(), anyString(), fileLink.capture(), anyString(), any(), any(Integer.class));

        assertEquals("Dựng video A (bản sửa)", title.getValue());
        // Không gửi trong request ⇒ phải giữ nguyên giá trị cũ, KHÔNG bị null hoá.
        assertEquals(EXISTING_DEADLINE, deadline.getValue());
        assertEquals("Long form", type.getValue());
        assertEquals(new BigDecimal("500000"), wageVND.getValue());
        assertEquals("https://old.link", fileLink.getValue());
    }

    // null deadline means "keep it", so removing one takes clearDeadline — the list's and detail panel's "Clear".
    @Test
    void clearDeadlineRemovesTheDeadline() {
        givenTask();

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder()
                .clearDeadline(true)
                .version(9)
                .build());

        ArgumentCaptor<LocalDateTime> deadline = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(taskRepository).casUpdateDetails(
                anyString(), anyString(), deadline.capture(), anyString(),
                any(), any(), any(), any(), any(),
                anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(), any(Integer.class));
        assertNull(deadline.getValue());
    }

    @Test
    void updatingOnlyTheWageKeepsTheTitle() {
        givenTask();

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder()
                .wageVND(new BigDecimal("900000"))
                .version(9)
                .build());

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<BigDecimal> wageVND = ArgumentCaptor.forClass(BigDecimal.class);
        verify(taskRepository).casUpdateDetails(
                anyString(), title.capture(), any(), anyString(),
                any(), any(), wageVND.capture(), any(), any(),
                anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(), any(Integer.class));

        assertEquals("Dựng video A", title.getValue(), "title không gửi ⇒ giữ nguyên");
        assertEquals(new BigDecimal("900000"), wageVND.getValue());
    }

    /**
     * "null = giữ nguyên" là ngữ nghĩa của partial update, KHÔNG phải "chuỗi rỗng cũng giữ nguyên":
     * title toàn khoảng trắng qua được {@code @Size} rồi bị {@code trim()} thành "" và xoá trắng
     * title trong DB. B1/B2 chặn bằng {@code @NotBlank}, đường này phải chặn tường minh ở service.
     */
    @Test
    void aBlankTitleIsRejectedInsteadOfWipingTheExistingOne() {
        givenTask();

        AppException ex = assertThrows(AppException.class, () -> taskService.updateTask(ADMIN_ID, TASK_ID,
                UpdateTaskRequest.builder().title("   ").version(9).build()));

        assertEquals(ErrorCode.TASK_TITLE_REQUIRED, ex.getErrorCode());
        verify(taskRepository, never()).casUpdateDetails(anyString(), anyString(), any(), anyString(), any(), any(),
                any(), any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(), any(Integer.class));
    }

    /**
     * R3' × path sửa task: task đã {@code Hoàn tất} phải giữ {@code deadline = null} dù request có gửi deadline — nếu
     * không, đường sửa thông tin trở thành cách đặt lại deadline cho task đã xong.
     */
    @Test
    void deadlineStaysNullWhenTheTaskIsCompleted() {
        givenTaskWithStatus(TaskStatusCatalog.COMPLETED);

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder()
                .deadline("2026-12-31T23:59:00Z")
                .version(9)
                .build());

        ArgumentCaptor<LocalDateTime> deadline = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(taskRepository).casUpdateDetails(anyString(), anyString(), deadline.capture(), anyString(),
                any(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), any(), any(Integer.class));

        assertNull(deadline.getValue(), "task Hoàn tất không được nhận lại deadline qua đường sửa task");
    }

    /**
     * Spec v2 R3' (Q5) — thay test cũ "deadlineStaysNullWhenTheTaskIsInRevision" (D2/RV 2026-09-10): Revision nay GIỮ hạn
     * chót, nên đường sửa task đặt được hạn cho nó như mọi trạng thái đang làm.
     */
    @Test
    void deadlineIsEditableWhileTheTaskIsInRevision_R3prime() {
        givenTaskWithStatus(TaskStatusCatalog.REVISION);
        LocalDateTime requested = LocalDateTime.of(2026, 12, 31, 23, 59);

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder()
                .deadline(requested + "Z")
                .version(9)
                .build());

        ArgumentCaptor<LocalDateTime> deadline = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(taskRepository).casUpdateDetails(anyString(), anyString(), deadline.capture(), anyString(),
                any(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), any(), any(Integer.class));

        assertEquals(requested, deadline.getValue(), "R3': Revision giữ và sửa được hạn chót");
    }

    /**
     * Mặt còn lại của R3' — luật chỉ áp cho Hoàn tất, mọi status khác vẫn sửa deadline bình thường.
     * Không có case này thì "luôn null hoá deadline" cũng làm test Hoàn tất ở trên xanh.
     */
    @Test
    void deadlineIsStillEditableWhileTheTaskIsInProgress() {
        givenTask();
        LocalDateTime requested = LocalDateTime.of(2026, 12, 31, 23, 59);

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder()
                .deadline(requested + "Z")
                .version(9)
                .build());

        ArgumentCaptor<LocalDateTime> deadline = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(taskRepository).casUpdateDetails(anyString(), anyString(), deadline.capture(), anyString(),
                any(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), any(), any(Integer.class));

        assertEquals(requested, deadline.getValue());
    }

    @Test
    void staleVersionIsRejected() {
        givenTask();
        when(taskRepository.casUpdateDetails(anyString(), anyString(), any(), anyString(), any(), any(), any(),
                any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(), any(Integer.class)))
                .thenReturn(0);

        AppException ex = assertThrows(AppException.class, () -> taskService.updateTask(ADMIN_ID, TASK_ID,
                UpdateTaskRequest.builder().title("x").version(1).build()));

        assertEquals(ErrorCode.TASK_VERSION_CONFLICT, ex.getErrorCode());
    }

    @Test
    void aMemberCannotUpdateTaskDetails() {
        givenTask();
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("editor-1", WORKSPACE_ID)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId("editor-1").workspaceId(WORKSPACE_ID).role(WorkspaceRole.MEMBER).build()));

        AppException ex = assertThrows(AppException.class, () -> taskService.updateTask("editor-1", TASK_ID,
                UpdateTaskRequest.builder().title("x").version(9).build()));

        assertEquals(ErrorCode.TASK_ACCESS_DENIED, ex.getErrorCode());
        verify(taskRepository, never()).casUpdateDetails(anyString(), anyString(), any(), anyString(), any(), any(),
                any(), any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(), any(Integer.class));
    }
    // ---- QA VQ-16: the task's Manager (null keeps, blank clears, an id sets — an active OWNER/ADMIN only) -----------

    private String managerWritten() {
        ArgumentCaptor<String> managerId = ArgumentCaptor.forClass(String.class);
        verify(taskRepository).casUpdateDetails(anyString(), anyString(), any(), anyString(), any(), any(), any(), any(),
                any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), managerId.capture(),
                any(Integer.class));
        return managerId.getValue();
    }

    @Test
    void anUpdateWithoutManagerKeepsTheManager() {
        givenTask();

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder().title("x").version(9).build());

        assertEquals("manager-old", managerWritten());
        verify(taskManagerResolver, never()).canBeManager(any(), any());
    }

    @Test
    void anEmptyManagerClearsIt() {
        givenTask();

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder().managerId("").version(9).build());

        assertNull(managerWritten());
        verify(taskManagerResolver, never()).canBeManager(any(), any());
    }

    @Test
    void anOwnerOrAdminCanBeSetAsManager() {
        givenTask();
        when(taskManagerResolver.canBeManager("owner-2", WORKSPACE_ID)).thenReturn(true);

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder().managerId("owner-2").version(9).build());

        assertEquals("owner-2", managerWritten());
    }

    @Test
    void someoneWhoCannotManageIsRefusedWith1595AndNothingIsWritten() {
        givenTask();
        when(taskManagerResolver.canBeManager("editor-1", WORKSPACE_ID)).thenReturn(false);

        AppException ex = assertThrows(AppException.class, () -> taskService.updateTask(ADMIN_ID, TASK_ID,
                UpdateTaskRequest.builder().managerId("editor-1").version(9).build()));

        assertEquals(ErrorCode.TASK_MANAGER_INVALID, ex.getErrorCode());
        assertEquals(1595, ErrorCode.TASK_MANAGER_INVALID.getCode());
        verify(taskRepository, never()).casUpdateDetails(anyString(), anyString(), any(), anyString(), any(), any(),
                any(), any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(),
                any(Integer.class));
    }

    /** The whole form sent back with the current Manager saves even after that person stopped being an admin. */
    @Test
    void sendingBackTheCurrentManagerIsNotReChecked() {
        givenTask();
        when(taskManagerResolver.canBeManager(any(), any())).thenReturn(false);

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder().managerId("manager-old").title("y").version(9)
                .build());

        assertEquals("manager-old", managerWritten());
    }

    // ---- QA R3 VQ-05: value (payroll) and wageVND (profit, list) are ONE wage figure ----------------------------------

    /** [value, wageVND, profitVND] as written by the CAS. */
    private BigDecimal[] moneyWritten() {
        ArgumentCaptor<BigDecimal> value = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> wageVND = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> profit = ArgumentCaptor.forClass(BigDecimal.class);
        verify(taskRepository).casUpdateDetails(anyString(), anyString(), any(), anyString(), value.capture(), any(),
                wageVND.capture(), any(), profit.capture(), anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), any(), any(Integer.class));
        return new BigDecimal[]{value.getValue(), wageVND.getValue(), profit.getValue()};
    }

    @Test
    void vq05_valueOnly_setsWageVndToo_andProfitUsesIt() {
        givenTask();

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder().value(new BigDecimal("200000")).version(9).build());

        BigDecimal[] money = moneyWritten();
        assertEquals(0, new BigDecimal("200000").compareTo(money[0]), "value");
        assertEquals(0, new BigDecimal("200000").compareTo(money[1]), "wageVND follows value");
        // 50 USD × 25 300 − 200 000
        assertEquals(0, new BigDecimal("1065000").compareTo(money[2]), "profit from the one wage");
    }

    @Test
    void vq05_wageVndOnly_setsValueToo() {
        givenTask();

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder().wageVND(new BigDecimal("900000")).version(9).build());

        BigDecimal[] money = moneyWritten();
        assertEquals(0, new BigDecimal("900000").compareTo(money[0]), "value (payroll) follows wageVND");
        assertEquals(0, new BigDecimal("900000").compareTo(money[1]));
    }

    @Test
    void vq05_bothSentAndDifferent_isRefusedWith1601_nothingWritten() {
        givenTask();

        AppException ex = assertThrows(AppException.class, () -> taskService.updateTask(ADMIN_ID, TASK_ID,
                UpdateTaskRequest.builder().value(new BigDecimal("200000")).wageVND(new BigDecimal("150000")).version(9)
                        .build()));

        assertEquals(ErrorCode.TASK_WAGE_MISMATCH, ex.getErrorCode());
        assertEquals(1601, ErrorCode.TASK_WAGE_MISMATCH.getCode());
        verify(taskRepository, never()).casUpdateDetails(anyString(), anyString(), any(), anyString(), any(), any(),
                any(), any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(),
                any(Integer.class));
    }

    @Test
    void vq05_bothSentAsTheSameAmount_isOneFigure_whateverTheScale() {
        givenTask();

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder().value(new BigDecimal("120000"))
                .wageVND(new BigDecimal("120000.00")).version(9).build());

        BigDecimal[] money = moneyWritten();
        assertEquals(0, new BigDecimal("120000").compareTo(money[0]));
        assertEquals(0, new BigDecimal("120000").compareTo(money[1]));
    }

    /** No money sent ⇒ the task's own pair is written back untouched (even a pair that disagrees from before the fix). */
    @Test
    void vq05_noMoneySent_keepsTheTasksOwnPair() {
        givenTask();

        taskService.updateTask(ADMIN_ID, TASK_ID, UpdateTaskRequest.builder().title("y").version(9).build());

        BigDecimal[] money = moneyWritten();
        assertEquals(new BigDecimal("100"), money[0]);
        assertEquals(new BigDecimal("500000"), money[1]);
    }

    // ---- V108: deadline time zones ----------------------------------------------------------------------------------

    private LocalDateTime patchDeadline(UpdateTaskRequest request) {
        taskService.updateTask(ADMIN_ID, TASK_ID, request);
        ArgumentCaptor<LocalDateTime> deadline = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(taskRepository).casUpdateDetails(anyString(), anyString(), deadline.capture(), anyString(),
                any(), any(), any(), any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), any(), any(Integer.class));
        return deadline.getValue();
    }

    @Test
    void patchWithADateAllDayAndZone_writesTheEndOfThatLocalDayAndItsReading() {
        givenTask();
        LocalDateTime written = patchDeadline(UpdateTaskRequest.builder().deadlineDate("2026-10-29").deadlineAllDay(true)
                .deadlineTimeZone("Europe/London").version(9).build());
        assertEquals(LocalDateTime.of(2026, 10, 29, 23, 59, 59), written);
        verify(taskRepository).setDeadlineReading(TASK_ID, true, "Europe/London");
    }

    @Test
    void patchWithAnOffset_isThatMoment() {
        givenTask();
        LocalDateTime written = patchDeadline(UpdateTaskRequest.builder().deadline("2026-10-29T12:00:00+01:00")
                .deadlineTimeZone("Europe/London").version(9).build());
        assertEquals(LocalDateTime.of(2026, 10, 29, 11, 0), written);
        verify(taskRepository).setDeadlineReading(TASK_ID, false, "Europe/London");
    }

    @Test
    void patchWithALegacyZoneLessValue_isVietnamWallTime() {
        givenTask();
        LocalDateTime written = patchDeadline(UpdateTaskRequest.builder().deadline("2026-10-29T18:00:00").version(9).build());
        assertEquals(LocalDateTime.of(2026, 10, 29, 11, 0), written);
        verify(taskRepository).setDeadlineReading(TASK_ID, false, "Asia/Ho_Chi_Minh");
    }

    @Test
    void patchWithoutADeadlineKeepsTheTasksOwnReading() {
        givenTask();
        LocalDateTime written = patchDeadline(UpdateTaskRequest.builder().title("Renamed").version(9).build());
        assertEquals(EXISTING_DEADLINE, written);
        verify(taskRepository).setDeadlineReading(TASK_ID, false, "Asia/Ho_Chi_Minh");
    }

    @Test
    void patchWithABadZoneIs400AndWritesNothing() {
        givenTask();
        AppException e = assertThrows(AppException.class, () -> taskService.updateTask(ADMIN_ID, TASK_ID,
                UpdateTaskRequest.builder().deadline("2026-10-29T11:00:00Z").deadlineTimeZone("Europe/Atlantis")
                        .version(9).build()));
        assertEquals(ErrorCode.BAD_REQUEST, e.getErrorCode());
        verify(taskRepository, never()).casUpdateDetails(anyString(), anyString(), any(), anyString(), any(), any(), any(),
                any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(),
                any(Integer.class));
    }
}
