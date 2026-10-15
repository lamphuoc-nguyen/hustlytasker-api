package xyz.hustlytasker.task.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.availability.service.AvailabilityCheckerService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskStatusRequest;
import xyz.hustlytasker.task.dto.response.TaskBatchResultResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskDeadlineFlags;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskPayrollPeriods;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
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

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.4) — the task service's side of a task's period, against mocks: every new task
 * gets the default (newest OPEN) period unless it names an OPEN one (1603/1604, nothing written), the move
 * {@code setPayrollPeriod} (OWNER/ADMIN, ACTIVE, plan, target and source OPEN, never cleared, versioned, locks before any write),
 * PATCH's {@code payrollPeriodId} (alone: one version step; with details: the move on the version the details produced), and the
 * LOCKED guard asked before a status write.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskPayrollPeriodServiceTest {

    private static final String WS = "ws-1";
    private static final String PROFILE = "p-1";
    private static final String ADMIN = "admin-1";
    private static final String EDITOR = "editor-1";
    private static final String TASK = "task-1";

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
    @Mock private AvailabilityCheckerService availabilityCheckerService;
    @Mock private Clock clock;
    @Mock private EntitlementsService entitlementsService;
    @Mock private TaskDeadlineFlags taskDeadlineFlags;
    @Mock private TaskManagerResolver taskManagerResolver;
    @Mock private xyz.hustlytasker.task.rank.PayrollCycleGateQuery payrollCycleGateQuery;
    @Mock private TaskTransitionGuard taskTransitionGuard;
    @Mock private TaskStatusRecorder taskStatusRecorder;
    @Mock private AutomationSwitches automationSwitches;
    @Mock private TaskPayrollPeriods taskPayrollPeriods;
    @Mock private xyz.hustlytasker.task.util.ClientLinkLookup clientLinkLookup;

    @org.mockito.Mock private xyz.hustlytasker.task.resource.TaskResourceService taskResources;
    @InjectMocks
    private TaskServiceImpl taskService;

    private final List<Task> saved = new ArrayList<>();
    private Task current;

    @BeforeEach
    void setUp() {
        when(rateLimitService.isTaskCreateAllowed(anyString())).thenReturn(true);
        when(rateLimitService.isTaskCreateAllowed(anyString(), anyInt())).thenReturn(true);
        when(workspaceRepository.findById(WS)).thenReturn(Optional.of(Workspace.builder().id(WS).name("Agency")
                .profileId(PROFILE).status(WorkspaceStatus.ACTIVE).build()));
        member(ADMIN, WorkspaceRole.ADMIN);
        member(EDITOR, WorkspaceRole.MEMBER);
        when(clock.instant()).thenReturn(Instant.now());
        when(clock.getZone()).thenReturn(ZoneId.systemDefault());
        when(taskDeadlineFlags.apply(any(TaskResponse.class))).thenAnswer(inv -> inv.getArgument(0));
        when(taskTransitionGuard.canTransition(any(), any())).thenReturn(true);
        when(taskRepository.save(any())).thenAnswer(inv -> {
            Task t = inv.getArgument(0);
            t.setId("new-" + (saved.size() + 1));
            saved.add(t);
            return t;
        });
        when(taskPayrollPeriods.defaultFor(WS)).thenReturn("p-default");
    }

    private void member(String userId, WorkspaceRole role) {
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, WS)).thenReturn(Optional.of(
                WorkspaceMember.builder().userId(userId).workspaceId(WS).role(role).build()));
    }

    /** The task as stored: version 4, in {@code periodId}; a successful period CAS reloads it moved and one version on. */
    private void givenTask(String status, String periodId) {
        current = Task.builder().id(TASK).title("Cut").workspaceId(WS).profileId(PROFILE).status(status)
                .assigneeId(EDITOR).payrollPeriodId(periodId).value(new BigDecimal("100")).wageVND(new BigDecimal("100"))
                .jobPriceUSD(BigDecimal.ONE).exchangeRate(BigDecimal.TEN).isArchived(false).version(4).build();
        when(taskRepository.findById(TASK)).thenAnswer(inv -> Optional.of(copy(current)));
        when(taskRepository.casSetPayrollPeriod(eq(TASK), anyString(), any())).thenAnswer(inv -> {
            Integer expected = inv.getArgument(2);
            if (!expected.equals(current.getVersion())) {
                return 0;
            }
            current.setPayrollPeriodId(inv.getArgument(1));
            current.setVersion(current.getVersion() + 1);
            return 1;
        });
        when(taskRepository.casUpdateDetails(anyString(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), anyInt())).thenAnswer(inv -> {
            if ((int) inv.getArgument(16) != current.getVersion()) {
                return 0;
            }
            current.setTitle(inv.getArgument(1));
            current.setVersion(current.getVersion() + 1);
            return 1;
        });
    }

    private static Task copy(Task t) {
        return Task.builder().id(t.getId()).title(t.getTitle()).workspaceId(t.getWorkspaceId()).profileId(t.getProfileId())
                .status(t.getStatus()).assigneeId(t.getAssigneeId()).payrollPeriodId(t.getPayrollPeriodId())
                .value(t.getValue()).wageVND(t.getWageVND()).jobPriceUSD(t.getJobPriceUSD()).exchangeRate(t.getExchangeRate())
                .isArchived(t.getIsArchived()).invoiceStatus(t.getInvoiceStatus()).invoiceId(t.getInvoiceId())
                .version(t.getVersion()).build();
    }

    // ---- creation ----------------------------------------------------------------------------------------------------

    @Test
    void aNewTaskWithoutAPeriodGetsTheNewestOpenOne_onTheSingleAndTheBatchPath_askedOncePerBatch() {
        taskService.createTask(ADMIN, WS, CreateTaskRequest.builder().title("One").build());
        taskService.createTaskBatch(ADMIN, WS, CreateTaskBatchRequest.builder().rows(List.of(
                CreateTaskBatchRequest.Row.builder().title("Two").build(),
                CreateTaskBatchRequest.Row.builder().title("Three").payrollPeriodId("  ").build())).build());

        assertEquals(List.of("p-default", "p-default", "p-default"), saved.stream().map(Task::getPayrollPeriodId).toList());
        verify(taskPayrollPeriods, times(2)).defaultFor(WS);
        verify(taskPayrollPeriods, never()).requireOpen(any(), any());
    }

    @Test
    void noOpenPeriodMeansATaskWithoutOne() {
        when(taskPayrollPeriods.defaultFor(WS)).thenReturn(null);
        taskService.createTask(ADMIN, WS, CreateTaskRequest.builder().title("One").build());
        assertNull(saved.get(0).getPayrollPeriodId());
    }

    @Test
    void aNamedPeriodIsCheckedOpenAndKept_theDefaultIsNotAsked() {
        when(taskPayrollPeriods.requireOpen("p-oct", WS)).thenReturn(
                new PayrollPeriodQuery.PeriodState("p-oct", "October 2026", PayrollPeriodQuery.PeriodStatus.OPEN));

        taskService.createTask(ADMIN, WS, CreateTaskRequest.builder().title("One").payrollPeriodId(" p-oct ").build());

        assertEquals("p-oct", saved.get(0).getPayrollPeriodId());
        verify(taskPayrollPeriods, never()).defaultFor(any());
        // Held (shared) before it is checked, and both before the INSERT: a Lock cannot stamp it in between.
        InOrder order = inOrder(taskPayrollPeriods, taskRepository);
        order.verify(taskPayrollPeriods).holdForMove(null, "p-oct");
        order.verify(taskPayrollPeriods).requireOpen("p-oct", WS);
        order.verify(taskRepository).save(any());
    }

    @Test
    void aNamedPeriodThatIsNotOpenOrNotHereRefusesTheCreateBeforeAnythingIsWritten() {
        when(taskPayrollPeriods.requireOpen("p-locked", WS)).thenThrow(new AppException(ErrorCode.PAYROLL_PERIOD_NOT_OPEN));
        when(taskPayrollPeriods.requireOpen("p-foreign", WS)).thenThrow(new AppException(ErrorCode.PAYROLL_PERIOD_NOT_FOUND));

        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN, assertThrows(AppException.class, () -> taskService.createTask(ADMIN, WS,
                CreateTaskRequest.builder().title("One").payrollPeriodId("p-locked").build())).getErrorCode());
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND, assertThrows(AppException.class, () -> taskService.createTask(ADMIN, WS,
                CreateTaskRequest.builder().title("One").payrollPeriodId("p-foreign").build())).getErrorCode());
        verify(taskRepository, never()).save(any());
    }

    @Test
    void aBatchNamesItsBadPeriod_wholeBatchRefusedOrTheRowSkipped_eachPeriodAskedOnce() {
        when(taskPayrollPeriods.openOrReason("p-locked", WS)).thenReturn(ErrorCode.PAYROLL_PERIOD_NOT_OPEN.getMessage());
        when(taskPayrollPeriods.openOrReason("p-ok", WS)).thenReturn(null);
        CreateTaskBatchRequest.Row ok = CreateTaskBatchRequest.Row.builder().title("Ok").payrollPeriodId("p-ok").build();
        CreateTaskBatchRequest.Row ok2 = CreateTaskBatchRequest.Row.builder().title("Ok2").payrollPeriodId("p-ok").build();
        CreateTaskBatchRequest.Row bad = CreateTaskBatchRequest.Row.builder().title("Bad").payrollPeriodId("p-locked").build();

        AppException ex = assertThrows(AppException.class, () -> taskService.createTaskBatch(ADMIN, WS,
                CreateTaskBatchRequest.builder().rows(List.of(ok, bad)).skipInvalid(false).build()));
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN, ex.getErrorCode());
        verify(taskRepository, never()).save(any());

        TaskBatchResultResponse result = taskService.createTaskBatch(ADMIN, WS,
                CreateTaskBatchRequest.builder().rows(List.of(ok, bad, ok2)).skipInvalid(true).build());
        assertEquals(2, result.getCount());
        assertEquals(1, result.getSkipped().get(0).getRowIndex());
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN.getMessage(), result.getSkipped().get(0).getReason());
        assertEquals(List.of("p-ok", "p-ok"), saved.stream().map(Task::getPayrollPeriodId).toList());
        verify(taskPayrollPeriods, times(2)).openOrReason("p-ok", WS); // once per batch, two batches
    }

    // ---- setPayrollPeriod ----------------------------------------------------------------------------------------------

    @Test
    void setPayrollPeriod_movesAnOpenTaskToAnOpenPeriod_locksFirst_versioned() {
        givenTask(TaskStatusCatalog.COMPLETED, "p-sep");

        TaskResponse res = taskService.setPayrollPeriod(ADMIN, TASK, "p-oct", 4);

        assertEquals("p-oct", res.getPayrollPeriodId());
        assertEquals(5, res.getVersion());
        InOrder order = inOrder(taskPayrollPeriods, taskRepository);
        order.verify(taskPayrollPeriods).holdForMove("p-sep", "p-oct");
        order.verify(taskPayrollPeriods).requireOpen("p-oct", WS);
        order.verify(taskPayrollPeriods).requireSourceReleasable(eq("p-sep"), any());
        order.verify(taskRepository).casSetPayrollPeriod(TASK, "p-oct", 4);
    }

    /**
     * Round E (owner Q1=B of 2026-10-13, undoes round D's 1610): a task on a client invoice changes period like any other —
     * the invoice keeps its own period, nothing about the invoice is asked or written.
     */
    @Test
    void roundE_setPayrollPeriod_anInvoicedTaskMovesLikeAnyOther() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "p-sep");
        current.setInvoiceStatus(InvoiceTaskStatus.INVOICED);
        current.setInvoiceId("inv-1");

        TaskResponse res = taskService.setPayrollPeriod(ADMIN, TASK, "p-oct", 4);

        assertEquals("p-oct", res.getPayrollPeriodId());
        assertEquals(5, res.getVersion());
        verify(taskRepository).casSetPayrollPeriod(TASK, "p-oct", 4);
        assertEquals("inv-1", current.getInvoiceId(), "the task stays on its invoice");
        assertEquals(InvoiceTaskStatus.INVOICED, current.getInvoiceStatus());
    }

    @Test
    void setPayrollPeriod_aTaskWithoutAPeriodJoinsOne() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, null);

        assertEquals("p-oct", taskService.setPayrollPeriod(ADMIN, TASK, "p-oct", 4).getPayrollPeriodId());
        verify(taskPayrollPeriods).holdForMove(null, "p-oct");
        verify(taskPayrollPeriods, never()).requireOpen(eq(null), any());
    }

    @Test
    void setPayrollPeriod_targetOrSourceNotOpenIsRefused_nothingWritten() {
        givenTask(TaskStatusCatalog.COMPLETED, "p-sep");
        when(taskPayrollPeriods.requireOpen("p-locked", WS)).thenThrow(new AppException(ErrorCode.PAYROLL_PERIOD_NOT_OPEN));
        when(taskPayrollPeriods.requireOpen("p-ghost", WS)).thenThrow(new AppException(ErrorCode.PAYROLL_PERIOD_NOT_FOUND));
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN, assertThrows(AppException.class,
                () -> taskService.setPayrollPeriod(ADMIN, TASK, "p-locked", 4)).getErrorCode());
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_FOUND, assertThrows(AppException.class,
                () -> taskService.setPayrollPeriod(ADMIN, TASK, "p-ghost", 4)).getErrorCode());

        // The source is LOCKED (or a CLOSED one whose snapshot holds the task): the task never leaves it — 1604 even though
        // the target is open (TaskPayrollPeriods.requireSourceReleasable; a missing source is 1604 there too).
        doThrow(new AppException(ErrorCode.PAYROLL_PERIOD_NOT_OPEN)).when(taskPayrollPeriods)
                .requireSourceReleasable(eq("p-sep"), any());
        assertEquals(ErrorCode.PAYROLL_PERIOD_NOT_OPEN, assertThrows(AppException.class,
                () -> taskService.setPayrollPeriod(ADMIN, TASK, "p-oct", 4)).getErrorCode());

        verify(taskRepository, never()).casSetPayrollPeriod(any(), any(), any());
    }

    @Test
    void setPayrollPeriod_neverClears_samePeriodIsANoOp_staleVersion1128() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "p-sep");
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(AppException.class,
                () -> taskService.setPayrollPeriod(ADMIN, TASK, "", 4)).getErrorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(AppException.class,
                () -> taskService.setPayrollPeriod(ADMIN, TASK, null, 4)).getErrorCode());

        TaskResponse same = taskService.setPayrollPeriod(ADMIN, TASK, "p-sep", 4);
        assertEquals(4, same.getVersion(), "same period: nothing written, whatever its state");
        verify(taskPayrollPeriods, never()).holdForMove(any(), any());

        assertEquals(ErrorCode.TASK_VERSION_CONFLICT, assertThrows(AppException.class,
                () -> taskService.setPayrollPeriod(ADMIN, TASK, "p-oct", 3)).getErrorCode());
        assertEquals("p-sep", current.getPayrollPeriodId());
    }

    @Test
    void setPayrollPeriod_isForWorkspaceAdmins_onAnActiveWorkspace_withinThePlan() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "p-sep");
        assertEquals(ErrorCode.TASK_ACCESS_DENIED, assertThrows(AppException.class,
                () -> taskService.setPayrollPeriod(EDITOR, TASK, "p-oct", 4)).getErrorCode());

        doThrow(new AppException(ErrorCode.BILLING_READ_ONLY)).when(entitlementsService).assertWriteAllowed(PROFILE);
        assertEquals(ErrorCode.BILLING_READ_ONLY, assertThrows(AppException.class,
                () -> taskService.setPayrollPeriod(ADMIN, TASK, "p-oct", 4)).getErrorCode());

        when(workspaceRepository.findById(WS)).thenReturn(Optional.of(Workspace.builder().id(WS).name("Agency")
                .profileId(PROFILE).status(WorkspaceStatus.SOFT_DELETED).build()));
        assertEquals(ErrorCode.WORKSPACE_NOT_ACTIVE, assertThrows(AppException.class,
                () -> taskService.setPayrollPeriod(ADMIN, TASK, "p-oct", 4)).getErrorCode());
        verify(taskRepository, never()).casSetPayrollPeriod(any(), any(), any());
    }

    // ---- PATCH /tasks/{id} payrollPeriodId ------------------------------------------------------------------------------

    @Test
    void patchWithOnlyThePeriod_movesWithoutADetailsWrite_oneVersionStep() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "p-sep");

        TaskResponse res = taskService.updateTask(ADMIN, TASK, UpdateTaskRequest.builder().payrollPeriodId("p-oct").version(4).build());

        assertEquals("p-oct", res.getPayrollPeriodId());
        assertEquals(5, res.getVersion());
        verify(taskRepository, never()).casUpdateDetails(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), anyInt());
    }

    @Test
    void patchWithDetailsAndThePeriod_checksThePeriodFirst_thenWritesBoth() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "p-sep");

        TaskResponse res = taskService.updateTask(ADMIN, TASK, UpdateTaskRequest.builder().title("Renamed")
                .payrollPeriodId("p-oct").version(4).build());

        assertEquals("Renamed", res.getTitle());
        assertEquals("p-oct", res.getPayrollPeriodId());
        assertEquals(6, res.getVersion());
        InOrder order = inOrder(taskPayrollPeriods, taskRepository);
        order.verify(taskPayrollPeriods).holdForMove("p-sep", "p-oct");
        order.verify(taskRepository).casUpdateDetails(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), eq(4));
        order.verify(taskRepository).casSetPayrollPeriod(TASK, "p-oct", 5);
    }

    /**
     * Round E (owner Q1=B): the PATCH body's period — the path of the task page, MCP update_task and MCP bulk_update
     * (TaskBulkServiceImpl.update -> updateTask) — moves a task on a client invoice like any other, alone or with details.
     */
    @Test
    void roundE_patchWithAPeriod_anInvoicedTaskMoves_aloneOrWithDetails() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "p-sep");
        current.setInvoiceStatus(InvoiceTaskStatus.INVOICED);
        current.setInvoiceId("inv-1");

        assertEquals("p-oct", taskService.updateTask(ADMIN, TASK, UpdateTaskRequest.builder().payrollPeriodId("p-oct")
                .version(4).build()).getPayrollPeriodId());
        verify(taskRepository).casSetPayrollPeriod(TASK, "p-oct", 4);

        TaskResponse both = taskService.updateTask(ADMIN, TASK, UpdateTaskRequest.builder().title("Renamed")
                .payrollPeriodId("p-nov").version(5).build());
        assertEquals("Renamed", both.getTitle());
        assertEquals("p-nov", both.getPayrollPeriodId());
        verify(taskRepository).casSetPayrollPeriod(TASK, "p-nov", 6);
        assertEquals("inv-1", current.getInvoiceId(), "the task stays on its invoice");
    }

    @Test
    void patchWithARefusedPeriodWritesNothing_andWithoutAPeriodNeverAsks() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "p-sep");
        when(taskPayrollPeriods.requireOpen("p-locked", WS)).thenThrow(new AppException(ErrorCode.PAYROLL_PERIOD_NOT_OPEN));

        assertThrows(AppException.class, () -> taskService.updateTask(ADMIN, TASK, UpdateTaskRequest.builder()
                .title("Renamed").payrollPeriodId("p-locked").version(4).build()));
        verify(taskRepository, never()).casUpdateDetails(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), anyInt());

        taskService.updateTask(ADMIN, TASK, UpdateTaskRequest.builder().title("Renamed").version(4).build());
        verify(taskPayrollPeriods, times(1)).holdForMove(any(), any()); // the refused request's only
        verify(taskRepository, never()).casSetPayrollPeriod(any(), any(), any());
    }

    // ---- money edit gate --------------------------------------------------------------------------------------------------

    @Test
    void aMoneyEditHoldsThePeriodBeforeAskingTheGate_andALockedPeriodRefusesIt() {
        givenTask(TaskStatusCatalog.COMPLETED, "p-sep");
        when(payrollCycleGateQuery.moneyEditClosure("p-sep", EDITOR))
                .thenReturn(Optional.of(xyz.hustlytasker.task.rank.PayrollCycleGateQuery.Closure.CYCLE_LOCKED));

        AppException ex = assertThrows(AppException.class, () -> taskService.updateTask(ADMIN, TASK,
                UpdateTaskRequest.builder().value(new BigDecimal("200")).version(4).build()));

        assertEquals(ErrorCode.PAYROLL_CYCLE_LOCKED, ex.getErrorCode());
        InOrder order = inOrder(taskPayrollPeriods, payrollCycleGateQuery);
        order.verify(taskPayrollPeriods).holdForMove(null, "p-sep");
        order.verify(payrollCycleGateQuery).moneyEditClosure("p-sep", EDITOR);
        verify(taskRepository, never()).casUpdateDetails(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), anyInt());

        // The same figure sent back (a form saved unchanged) is no money edit: nothing held, nothing asked.
        org.mockito.Mockito.clearInvocations(taskPayrollPeriods, payrollCycleGateQuery);
        taskService.updateTask(ADMIN, TASK, UpdateTaskRequest.builder().value(new BigDecimal("100.00")).version(4).build());
        verify(taskPayrollPeriods, never()).holdForMove(any(), any());
        verify(payrollCycleGateQuery, never()).moneyEditClosure(any(), any());
    }

    // ---- LOCKED guard on status moves ---------------------------------------------------------------------------------

    @Test
    void aMoveOutOfCompletedAsksTheGuardBeforeAnyWrite_andARefusalWritesNothing() {
        givenTask(TaskStatusCatalog.COMPLETED, "p-locked");
        doThrow(new AppException(ErrorCode.PAYROLL_CYCLE_LOCKED)).when(taskPayrollPeriods)
                .ensureStatusMoveAllowed(any(), eq(TaskStatusCatalog.REVIEW_A6));

        AppException ex = assertThrows(AppException.class, () -> taskService.updateTaskStatus(ADMIN, TASK,
                UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVIEW_A6).version(4).build()));

        assertEquals(ErrorCode.PAYROLL_CYCLE_LOCKED, ex.getErrorCode());
        verify(taskRepository, never()).casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt());
    }

    @Test
    void aMoveThatTouchesNoPayNeverAsksTheGuard() {
        givenTask(TaskStatusCatalog.IN_PROGRESS, "p-locked");
        when(taskRepository.casUpdateStatus(any(), any(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);

        taskService.updateTaskStatus(ADMIN, TASK, UpdateTaskStatusRequest.builder().status(TaskStatusCatalog.REVIEW_A2)
                .version(4).build());

        verify(taskPayrollPeriods, never()).ensureStatusMoveAllowed(any(), any());
    }
}
