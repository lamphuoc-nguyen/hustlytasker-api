package xyz.hustlytasker.payroll.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.ClosePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.request.CreatePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.request.RenamePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.response.ClosePayrollPeriodResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodListResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodResponse;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.payroll.util.PayrollCloseRule;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Payroll period round A — periods CRUD and Close (plan §2.1, §4.5), pure Mockito: name rules (trim, blank = suggestion in
 * English, case-insensitive uniqueness 1606, race → 1606), delete only OPEN and empty (1609), Close preconditions
 * (1355/1197/1605/1604, reviewed) and the move of the unfinished tasks; money in the list only for workspace admins.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayrollPeriodServiceImplTest {

    private static final String WS = "ws-1";
    private static final String PROFILE = "profile-1";
    private static final String CALLER = "admin-1";

    @Mock private PayrollAccessGuard accessGuard;
    @Mock private PayrollPeriodRepository payrollPeriodRepository;
    @Mock private PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Mock private PayrollRepository payrollRepository;
    @Mock private MonthlyBonusRepository monthlyBonusRepository;
    @Mock private TaskRepository taskRepository;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private UserRepository userRepository;
    @Mock private AuditLogService auditLogService;

    private final Clock clock = Clock.fixed(Instant.parse("2026-10-12T03:00:00Z"), ZoneId.of("Asia/Ho_Chi_Minh"));
    private PayrollPeriodServiceImpl service;

    record Stats(String getPayrollPeriodId, Long getTaskCount, Long getCompletedCount, BigDecimal getCompletedValue)
            implements TaskRepository.PeriodTaskStats {
    }

    record MoveCount(String getPayrollPeriodId, Long getTaskCount) implements PayrollPeriodItemRepository.PeriodTaskCount {
    }

    @BeforeEach
    void setUp() {
        service = new PayrollPeriodServiceImpl(accessGuard, payrollPeriodRepository, payrollPeriodItemRepository, payrollRepository,
                monthlyBonusRepository, taskRepository, workspaceMemberRepository, userRepository, auditLogService, clock);
        when(accessGuard.requireWriter(CALLER, WS)).thenReturn(Workspace.builder().id(WS).profileId(PROFILE).build());
        when(payrollPeriodRepository.saveAndFlush(any(PayrollPeriod.class))).thenAnswer(inv -> {
            PayrollPeriod p = inv.getArgument(0);
            p.setId("new-id");
            return p;
        });
    }

    private static PayrollPeriod period(String id, String name, PayrollPeriodStatus status, LocalDateTime createdAt) {
        PayrollPeriod p = PayrollPeriod.builder().id(id).workspaceId(WS).name(name).status(status).version(2).build();
        p.setCreatedAt(createdAt);
        return p;
    }

    // ---- create / names -----------------------------------------------------------------------------------------

    @Test
    void create_trimsTheName_andOpensThePeriod() {
        PayrollPeriodResponse response = service.createPeriod(CALLER, WS, CreatePayrollPeriodRequest.builder()
                .name("  Tháng 10 — Ronda  ").build());

        ArgumentCaptor<PayrollPeriod> saved = ArgumentCaptor.forClass(PayrollPeriod.class);
        verify(payrollPeriodRepository).saveAndFlush(saved.capture());
        assertEquals("Tháng 10 — Ronda", saved.getValue().getName());
        assertEquals(PayrollPeriodStatus.OPEN, saved.getValue().getStatus());
        assertEquals(WS, saved.getValue().getWorkspaceId());
        assertEquals(PROFILE, saved.getValue().getProfileId());
        assertEquals(CALLER, saved.getValue().getOpenedById());
        assertEquals("OPEN", response.getStatus());
        assertEquals(0L, response.getTaskCount());
    }

    @Test
    void create_blankName_takesTheSuggestion_theMonthAfterTheNewestPeriodsMonth_inEnglish() {
        PayrollPeriod newest = period("p2", "Whatever", PayrollPeriodStatus.OPEN, LocalDateTime.of(2026, 10, 3, 8, 0));
        PayrollPeriod older = period("p1", "November 2026", PayrollPeriodStatus.CLOSED, LocalDateTime.of(2026, 9, 1, 8, 0));
        when(payrollPeriodRepository.findByWorkspaceIdOrderByCreatedAtDescIdDesc(WS)).thenReturn(List.of(newest, older));

        service.createPeriod(CALLER, WS, CreatePayrollPeriodRequest.builder().name("   ").build());

        ArgumentCaptor<PayrollPeriod> saved = ArgumentCaptor.forClass(PayrollPeriod.class);
        verify(payrollPeriodRepository).saveAndFlush(saved.capture());
        assertEquals("December 2026", saved.getValue().getName(), "October -> November is taken (any case) -> December");
    }

    @Test
    void create_noPeriodYet_suggestsTheCurrentMonth() {
        when(payrollPeriodRepository.findByWorkspaceIdOrderByCreatedAtDescIdDesc(WS)).thenReturn(List.of());
        service.createPeriod(CALLER, WS, new CreatePayrollPeriodRequest());
        ArgumentCaptor<PayrollPeriod> saved = ArgumentCaptor.forClass(PayrollPeriod.class);
        verify(payrollPeriodRepository).saveAndFlush(saved.capture());
        assertEquals("October 2026", saved.getValue().getName());
    }

    @Test
    void create_nameTakenIgnoringCase_is1606_andARaceOnTheUniqueIndexToo() {
        when(payrollPeriodRepository.existsByWorkspaceIdAndNameIgnoreCase(WS, "october 2026")).thenReturn(true);
        assertCode(ErrorCode.PAYROLL_PERIOD_NAME_TAKEN,
                () -> service.createPeriod(CALLER, WS, CreatePayrollPeriodRequest.builder().name("october 2026").build()));
        verify(payrollPeriodRepository, never()).saveAndFlush(any());

        when(payrollPeriodRepository.saveAndFlush(any(PayrollPeriod.class)))
                .thenThrow(new DataIntegrityViolationException("PayrollPeriod_workspaceId_name_key"));
        assertCode(ErrorCode.PAYROLL_PERIOD_NAME_TAKEN,
                () -> service.createPeriod(CALLER, WS, CreatePayrollPeriodRequest.builder().name("Another").build()));
    }

    @Test
    void create_nameLongerThan100_isRefused() {
        assertCode(ErrorCode.BAD_REQUEST,
                () -> service.createPeriod(CALLER, WS, CreatePayrollPeriodRequest.builder().name("x".repeat(101)).build()));
    }

    // ---- rename -------------------------------------------------------------------------------------------------

    @Test
    void rename_anyStatus_underThePeriodLock_casOnTheReadVersion() {
        PayrollPeriod closed = period("p1", "October 2026", PayrollPeriodStatus.CLOSED, LocalDateTime.now());
        when(accessGuard.loadPeriod(WS, "p1")).thenReturn(closed);
        when(payrollPeriodRepository.casRename(eq("p1"), eq("Oct 2026 (Ronda)"), any(), eq(2))).thenReturn(1);
        when(payrollPeriodRepository.findById("p1")).thenReturn(Optional.of(closed));

        service.renamePeriod(CALLER, WS, "p1", RenamePayrollPeriodRequest.builder().name(" Oct 2026 (Ronda) ").build());

        InOrder order = inOrder(accessGuard, payrollPeriodRepository);
        order.verify(accessGuard).lockPeriod("p1");
        order.verify(accessGuard).loadPeriod(WS, "p1");
        order.verify(payrollPeriodRepository).casRename(eq("p1"), eq("Oct 2026 (Ronda)"), any(), eq(2));
    }

    @Test
    void rename_toAnotherPeriodsName_is1606_sameNameIsANoOp() {
        PayrollPeriod p = period("p1", "October 2026", PayrollPeriodStatus.OPEN, LocalDateTime.now());
        when(accessGuard.loadPeriod(WS, "p1")).thenReturn(p);
        when(payrollPeriodRepository.existsOtherByWorkspaceIdAndNameIgnoreCase(WS, "SEPTEMBER 2026", "p1")).thenReturn(true);
        assertCode(ErrorCode.PAYROLL_PERIOD_NAME_TAKEN,
                () -> service.renamePeriod(CALLER, WS, "p1", RenamePayrollPeriodRequest.builder().name("SEPTEMBER 2026").build()));

        service.renamePeriod(CALLER, WS, "p1", RenamePayrollPeriodRequest.builder().name("October 2026").build());
        verify(payrollPeriodRepository, never()).casRename(any(), any(), any(), anyInt());
    }

    // ---- delete -------------------------------------------------------------------------------------------------

    @Test
    void delete_onlyOpenAndEmpty_else1609() {
        PayrollPeriod p = period("p1", "October 2026", PayrollPeriodStatus.LOCKED, LocalDateTime.now());
        when(accessGuard.loadPeriod(WS, "p1")).thenReturn(p);
        assertCode(ErrorCode.PAYROLL_PERIOD_NOT_EMPTY, () -> service.deletePeriod(CALLER, WS, "p1"));

        p.setStatus(PayrollPeriodStatus.OPEN);
        when(taskRepository.existsByWorkspaceIdAndPayrollPeriodId(WS, "p1")).thenReturn(true);
        assertCode(ErrorCode.PAYROLL_PERIOD_NOT_EMPTY, () -> service.deletePeriod(CALLER, WS, "p1"));

        when(taskRepository.existsByWorkspaceIdAndPayrollPeriodId(WS, "p1")).thenReturn(false);
        when(payrollRepository.existsByWorkspaceIdAndPayrollPeriodId(WS, "p1")).thenReturn(true);
        assertCode(ErrorCode.PAYROLL_PERIOD_NOT_EMPTY, () -> service.deletePeriod(CALLER, WS, "p1"));

        when(payrollRepository.existsByWorkspaceIdAndPayrollPeriodId(WS, "p1")).thenReturn(false);
        when(payrollPeriodRepository.casDeleteOpen("p1", 2)).thenThrow(new DataIntegrityViolationException("fk"));
        assertCode(ErrorCode.PAYROLL_PERIOD_NOT_EMPTY, () -> service.deletePeriod(CALLER, WS, "p1"));
    }

    @Test
    void delete_emptyOpen_isDeleted_andAuditedBare() {
        when(accessGuard.loadPeriod(WS, "p1")).thenReturn(period("p1", "October 2026", PayrollPeriodStatus.OPEN, LocalDateTime.now()));
        when(payrollPeriodRepository.casDeleteOpen("p1", 2)).thenReturn(1);

        service.deletePeriod(CALLER, WS, "p1");

        verify(auditLogService).record(eq(WS), eq(PROFILE), eq(CALLER), eq("payroll.period_deleted"), eq("PayrollPeriod"), eq("p1"),
                any(), any());
    }

    // ---- close --------------------------------------------------------------------------------------------------

    @Test
    void close_preconditions() {
        PayrollPeriod p = period("p1", "October 2026", PayrollPeriodStatus.OPEN, LocalDateTime.now());
        when(accessGuard.loadPeriod(WS, "p1")).thenReturn(p);
        ClosePayrollPeriodRequest reviewed = ClosePayrollPeriodRequest.builder().reviewed(true).build();

        assertCode(ErrorCode.BAD_REQUEST, () -> service.closePeriod(CALLER, WS, "p1",
                ClosePayrollPeriodRequest.builder().reviewed(false).build()));
        assertCode(ErrorCode.PAYROLL_CYCLE_NOT_LOCKED, () -> service.closePeriod(CALLER, WS, "p1", reviewed));
        p.setStatus(PayrollPeriodStatus.CLOSED);
        assertCode(ErrorCode.PAYROLL_CYCLE_LOCKED, () -> service.closePeriod(CALLER, WS, "p1", reviewed));

        p.setStatus(PayrollPeriodStatus.LOCKED);
        when(payrollPeriodItemRepository.findTaskIdsCloseWouldMove(WS, "p1", PayrollCloseRule.CANCELLED,
                PayrollCloseRule.COMPLETED, PayrollPeriodStatus.OPEN, PayrollPeriodItemKind.TASK))
                .thenReturn(List.of("t-running", "t-completed-after-payment"));
        assertCode(ErrorCode.PAYROLL_PERIOD_HAS_UNFINISHED_TASKS, () -> service.closePeriod(CALLER, WS, "p1", reviewed));

        when(accessGuard.loadPeriod(WS, "p2")).thenReturn(period("p2", "November 2026", PayrollPeriodStatus.LOCKED, LocalDateTime.now()));
        assertCode(ErrorCode.PAYROLL_PERIOD_NOT_OPEN, () -> service.closePeriod(CALLER, WS, "p1",
                ClosePayrollPeriodRequest.builder().reviewed(true).moveUnfinishedTo("p2").build()));
        assertCode(ErrorCode.PAYROLL_PERIOD_NOT_OPEN, () -> service.closePeriod(CALLER, WS, "p1",
                ClosePayrollPeriodRequest.builder().reviewed(true).moveUnfinishedTo("p1").build()));

        verify(payrollPeriodItemRepository, never()).moveTasksAtClose(any(), any(), any(), any(), any(), any());
        verify(payrollPeriodItemRepository, never()).detachCancelledTasksAtClose(any(), any(), any(), any());
        verify(payrollPeriodRepository, never()).casClose(any(), any(), any(), anyInt());
    }

    @Test
    void close_movesTheUnfinishedTasks_detachesTheCancelledOnes_holdsBothPeriodsInIdOrder_thenCloses() {
        when(accessGuard.loadPeriod(WS, "p9")).thenReturn(period("p9", "October 2026", PayrollPeriodStatus.LOCKED, LocalDateTime.now()));
        when(accessGuard.loadPeriod(WS, "p1")).thenReturn(period("p1", "November 2026", PayrollPeriodStatus.OPEN, LocalDateTime.now()));
        when(payrollPeriodItemRepository.findTaskIdsCloseWouldMove(WS, "p9", PayrollCloseRule.CANCELLED,
                PayrollCloseRule.COMPLETED, PayrollPeriodStatus.OPEN, PayrollPeriodItemKind.TASK)).thenReturn(List.of("t1", "t2"));
        when(payrollPeriodItemRepository.moveTasksAtClose(WS, "p9", "p1", PayrollCloseRule.CANCELLED, PayrollCloseRule.COMPLETED,
                PayrollPeriodItemKind.TASK)).thenReturn(2);
        when(payrollPeriodItemRepository.findCancelledTaskIdsToDetach(WS, "p9", PayrollCloseRule.CANCELLED,
                PayrollPeriodItemKind.TASK)).thenReturn(List.of("t-cancelled"));
        when(payrollPeriodItemRepository.detachCancelledTasksAtClose(WS, "p9", PayrollCloseRule.CANCELLED,
                PayrollPeriodItemKind.TASK)).thenReturn(1);
        when(payrollPeriodRepository.casClose(eq("p9"), any(), eq(CALLER), eq(2))).thenReturn(1);
        when(payrollPeriodRepository.findById("p9"))
                .thenReturn(Optional.of(period("p9", "October 2026", PayrollPeriodStatus.CLOSED, LocalDateTime.now())));

        ClosePayrollPeriodResponse response = service.closePeriod(CALLER, WS, "p9",
                ClosePayrollPeriodRequest.builder().reviewed(true).moveUnfinishedTo("p1").build());

        InOrder order = inOrder(accessGuard, payrollPeriodItemRepository, payrollPeriodRepository);
        order.verify(accessGuard).lockPeriod("p1");
        order.verify(accessGuard).lockPeriod("p9");
        order.verify(payrollPeriodItemRepository).moveTasksAtClose(WS, "p9", "p1", PayrollCloseRule.CANCELLED,
                PayrollCloseRule.COMPLETED, PayrollPeriodItemKind.TASK);
        order.verify(payrollPeriodItemRepository).detachCancelledTasksAtClose(WS, "p9", PayrollCloseRule.CANCELLED,
                PayrollPeriodItemKind.TASK);
        order.verify(payrollPeriodRepository).casClose(eq("p9"), any(), eq(CALLER), eq(2));
        assertEquals(2, response.getMovedTaskCount());
        assertEquals("p1", response.getMovedToPeriodId());
        assertEquals(1, response.getDetachedTaskCount());
        assertEquals("CLOSED", response.getPeriod().getStatus());
        assertTrue(response.getUnpaidEditors().isEmpty());
    }

    @Test
    void close_nothingToMove_ignoresTheTarget_onlyCancelledTasksNeedNoTarget() {
        when(accessGuard.loadPeriod(WS, "p9")).thenReturn(period("p9", "October 2026", PayrollPeriodStatus.LOCKED, LocalDateTime.now()));
        when(payrollPeriodItemRepository.findTaskIdsCloseWouldMove(any(), any(), any(), any(), any(), any())).thenReturn(List.of());
        when(payrollPeriodItemRepository.findCancelledTaskIdsToDetach(WS, "p9", PayrollCloseRule.CANCELLED,
                PayrollPeriodItemKind.TASK)).thenReturn(List.of("t-cancelled"));
        when(payrollPeriodItemRepository.detachCancelledTasksAtClose(WS, "p9", PayrollCloseRule.CANCELLED,
                PayrollPeriodItemKind.TASK)).thenReturn(1);
        when(payrollPeriodRepository.casClose(eq("p9"), any(), eq(CALLER), eq(2))).thenReturn(1);
        when(payrollPeriodRepository.findById("p9"))
                .thenReturn(Optional.of(period("p9", "October 2026", PayrollPeriodStatus.CLOSED, LocalDateTime.now())));

        ClosePayrollPeriodResponse response = service.closePeriod(CALLER, WS, "p9",
                ClosePayrollPeriodRequest.builder().reviewed(true).moveUnfinishedTo("unknown").build());

        assertEquals(0, response.getMovedTaskCount());
        assertNull(response.getMovedToPeriodId());
        assertEquals(1, response.getDetachedTaskCount());
        verify(accessGuard, never()).loadPeriod(WS, "unknown");
        verify(payrollPeriodItemRepository, never()).moveTasksAtClose(any(), any(), any(), any(), any(), any());
    }

    // ---- list ---------------------------------------------------------------------------------------------------

    @Test
    void list_countsForEveryone_moneyOnlyForWorkspaceAdmins_defaultIsTheNewestOpen() {
        PayrollPeriod lockedNewer = period("p3", "November 2026", PayrollPeriodStatus.LOCKED, LocalDateTime.of(2026, 11, 1, 0, 0));
        PayrollPeriod open = period("p2", "October 2026", PayrollPeriodStatus.OPEN, LocalDateTime.of(2026, 10, 1, 0, 0));
        when(payrollPeriodRepository.findByWorkspaceIdOrderByCreatedAtDescIdDesc(WS)).thenReturn(List.of(lockedNewer, open));
        when(taskRepository.payrollPeriodTaskStats(WS, TaskStatusCatalog.SALARY_COMPLETED))
                .thenReturn(List.of(new Stats("p2", 5L, 2L, new BigDecimal("300.000"))));
        // 5 tasks, 2 Completed, 1 cancelled: Close would move the 2 others (the cancelled one is detached, not moved).
        when(payrollPeriodItemRepository.countTasksCloseWouldMoveByPeriod(WS, PayrollCloseRule.CANCELLED,
                PayrollCloseRule.COMPLETED, PayrollPeriodStatus.OPEN, PayrollPeriodItemKind.TASK))
                .thenReturn(List.of(new MoveCount("p2", 2L)));

        when(workspaceMemberRepository.findByUserIdAndWorkspaceId("editor", WS))
                .thenReturn(Optional.of(WorkspaceMember.builder().userId("editor").workspaceId(WS).role(WorkspaceRole.MEMBER).build()));
        PayrollPeriodListResponse forEditor = service.listPeriods("editor", WS);
        assertEquals(List.of("p3", "p2"), forEditor.getPeriods().stream().map(PayrollPeriodResponse::getId).toList());
        assertEquals("p2", forEditor.getDefaultPeriodId());
        assertEquals("December 2026", forEditor.getSuggestedName());
        PayrollPeriodResponse row = forEditor.getPeriods().get(1);
        assertEquals(5L, row.getTaskCount());
        assertEquals(2L, row.getCompletedTaskCount());
        assertEquals(2L, row.getUnfinishedTaskCount());
        assertEquals(0L, forEditor.getPeriods().get(0).getUnfinishedTaskCount());
        assertNull(row.getPayTotalVnd());
        assertNull(forEditor.getTasksWithoutPeriodCount());

        Workspace workspace = Workspace.builder().id(WS).profileId(PROFILE).build();
        when(accessGuard.requireMember(anyString(), eq(WS))).thenReturn(workspace);
        when(workspaceMemberRepository.findByUserIdAndWorkspaceId(CALLER, WS))
                .thenReturn(Optional.of(WorkspaceMember.builder().userId(CALLER).workspaceId(WS).role(WorkspaceRole.ADMIN).build()));
        when(taskRepository.countByWorkspaceIdAndPayrollPeriodIdIsNullAndIsArchivedFalse(WS)).thenReturn(4L);
        when(accessGuard.canReadPayroll(CALLER, workspace)).thenReturn(true);
        PayrollPeriodListResponse forAdmin = service.listPeriods(CALLER, WS);
        assertEquals(new BigDecimal("300"), forAdmin.getPeriods().get(1).getPayTotalVnd());
        assertEquals(BigDecimal.ZERO, forAdmin.getPeriods().get(0).getPayTotalVnd());
        assertEquals(4L, forAdmin.getTasksWithoutPeriodCount());
        verify(accessGuard).requireMember(CALLER, WS);
        verify(accessGuard, never()).requireWriter(anyString(), anyString());

        // Round D (review finding): a workspace ADMIN who is not Profile ADMIN (refused the Salary page, 1103) keeps the counts
        // and the "tasks without a period" count, but gets no money.
        when(accessGuard.canReadPayroll(CALLER, workspace)).thenReturn(false);
        PayrollPeriodListResponse forWorkspaceAdminOnly = service.listPeriods(CALLER, WS);
        assertNull(forWorkspaceAdminOnly.getPeriods().get(1).getPayTotalVnd());
        assertNull(forWorkspaceAdminOnly.getPeriods().get(1).getBonusTotalVnd());
        assertEquals(2L, forWorkspaceAdminOnly.getPeriods().get(1).getUnfinishedTaskCount());
        assertEquals(4L, forWorkspaceAdminOnly.getTasksWithoutPeriodCount());
    }

    private static void assertCode(ErrorCode expected, org.junit.jupiter.api.function.Executable call) {
        AppException e = assertThrows(AppException.class, call);
        assertEquals(expected, e.getErrorCode());
    }
}
