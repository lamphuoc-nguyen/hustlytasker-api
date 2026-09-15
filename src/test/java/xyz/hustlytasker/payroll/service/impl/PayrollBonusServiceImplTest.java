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
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.response.MonthlyBonusResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollLockStatusResponse;
import xyz.hustlytasker.payroll.entity.BonusConfig;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayrollLock;
import xyz.hustlytasker.payroll.repository.BonusConfigRepository;
import xyz.hustlytasker.payroll.repository.ErrorLogRepository;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.util.PayrollCycleResolver;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F13 Giai đoạn D — pure Mockito, no Docker. Covers every {@code alt} branch in
 * {@code F13_PAYROLL_CHECKLIST.md} §3 cluster 2/5 that {@link PayrollBonusServiceImpl} owns: msg#11
 * (workspace guard), msg#15 (fast pre-check lock), msg#19 (no completed tasks), msg#22 (authoritative
 * re-check race), D10's create-order, D8's shadow-mode write, and D9's "missing config still locks"
 * judgment call. The real advisory lock itself (msg#21) can't be exercised here — Mockito has no
 * Postgres — see {@code PayrollBonusCalculationRaceIntegrationTest} for that.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayrollBonusServiceImplTest {

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String EDITOR_1 = "editor-1";
    private static final String EDITOR_2 = "editor-2";

    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private PayrollCycleResolver payrollCycleResolver;
    @Mock private TaskRepository taskRepository;
    @Mock private ErrorLogRepository errorLogRepository;
    @Mock private BonusConfigRepository bonusConfigRepository;
    @Mock private MonthlyRankRepository monthlyRankRepository;
    @Mock private MonthlyBonusRepository monthlyBonusRepository;
    @Mock private PayrollLockRepository payrollLockRepository;
    @Mock private AuditLogService auditLogService;
    @Mock private PayrollRepository payrollRepository;

    private PayrollBonusServiceImpl service;
    private Workspace workspace;
    private PayrollCycleResolver.Cycle cycle;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-08-30T10:00:00Z"), ZoneId.systemDefault());
        service = new PayrollBonusServiceImpl(workspaceAccessService, payrollCycleResolver, taskRepository,
                errorLogRepository, bonusConfigRepository, monthlyRankRepository, monthlyBonusRepository,
                payrollLockRepository, auditLogService, clock,
                // F17 E: gate gói — mock no-op
                org.mockito.Mockito.mock(xyz.hustlytasker.billing.service.EntitlementsService.class),
                // AF B2 (N46): ghi đòi Profile ADMIN — mock no-op, luật được ghim ở ProfileLevelWriteRoleIntegrationTest
                org.mockito.Mockito.mock(xyz.hustlytasker.tenant.service.ProfileAccessService.class),
                payrollRepository);

        workspace = Workspace.builder().id(WORKSPACE_ID).name("Tháng 8/2026").profileId("profile-1")
                .status(WorkspaceStatus.ACTIVE).cycleMonth(8).cycleYear(2026).build();
        cycle = new PayrollCycleResolver.Cycle(8, 2026);

        when(payrollCycleResolver.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(workspace);
        when(payrollCycleResolver.resolveCycle(workspace)).thenReturn(cycle);
        when(payrollCycleResolver.resolveProfileId(workspace)).thenReturn("profile-1");
        when(monthlyRankRepository.save(any(MonthlyRank.class))).thenAnswer(inv -> inv.getArgument(0));
        when(monthlyBonusRepository.save(any(MonthlyBonus.class))).thenAnswer(inv -> {
            MonthlyBonus b = inv.getArgument(0);
            if (b.getId() == null) b.setId("bonus-" + b.getUserId());
            return b;
        });
        when(payrollLockRepository.save(any(PayrollLock.class))).thenAnswer(inv -> {
            PayrollLock l = inv.getArgument(0);
            if (l.getId() == null) l.setId("lock-1");
            return l;
        });
    }

    private TaskRepository.AssigneeRevenueProjection projection(String assigneeId, BigDecimal total, long count) {
        return new TaskRepository.AssigneeRevenueProjection() {
            public String getAssigneeId() { return assigneeId; }
            public BigDecimal getTotalValue() { return total; }
            public Long getTaskCount() { return count; }
        };
    }

    // msg#11 — WorkspaceRole.ADMIN guard fails -> propagates, nothing else runs.
    @Test
    void calculate_notWorkspaceAdmin_throwsAndTouchesNothingElse() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        AppException ex = assertThrows(AppException.class, () -> service.calculate(ADMIN_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, ex.getErrorCode());
        verifyNoInteractions(payrollLockRepository, monthlyRankRepository, monthlyBonusRepository, auditLogService);
    }

    // msg#14-15 — fast pre-check sees an already-locked cycle, fails BEFORE the advisory lock is taken.
    @Test
    void calculate_cycleAlreadyLocked_fastPreCheckBlocksBeforeAdvisoryLock() {
        PayrollLock existingLock = PayrollLock.builder().id("lock-0").isLocked(true).build();
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.of(existingLock));

        AppException ex = assertThrows(AppException.class, () -> service.calculate(ADMIN_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.PAYROLL_CYCLE_LOCKED, ex.getErrorCode());
        verify(payrollLockRepository, never()).acquireAdvisoryLock(anyString());
    }

    // msg#19 — no SALARY_COMPLETED revenue at all.
    @Test
    void calculate_noCompletedTasks_throwsPayrollNoCompletedTasks() {
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.empty());
        when(taskRepository.sumValueByAssigneeIdForStatuses(eq(WORKSPACE_ID), anyCollection()))
                .thenReturn(List.of());
        when(errorLogRepository.sumCalculatedScoreByUserIdForWorkspace(WORKSPACE_ID)).thenReturn(List.of());

        AppException ex = assertThrows(AppException.class, () -> service.calculate(ADMIN_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.PAYROLL_NO_COMPLETED_TASKS, ex.getErrorCode());
    }

    // msg#22-23 — authoritative re-check INSIDE the (mocked no-op) advisory lock loses the race, even
    // though the msg#14 fast pre-check above passed. Proves the two-layer defence is actually two calls,
    // not one reused check.
    @Test
    void calculate_raceLostOnAuthoritativeRecheck_throwsRaceLostNotCycleLocked() {
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.empty()) // msg#14 fast pre-check: not locked yet
                .thenReturn(Optional.of(PayrollLock.builder().id("racer-lock").isLocked(true).build())); // msg#22
        when(taskRepository.sumValueByAssigneeIdForStatuses(eq(WORKSPACE_ID), anyCollection()))
                .thenReturn(List.of(projection(EDITOR_1, BigDecimal.valueOf(1000), 3L)));
        when(errorLogRepository.sumCalculatedScoreByUserIdForWorkspace(WORKSPACE_ID)).thenReturn(List.of());
        when(bonusConfigRepository.findByProfileId("profile-1")).thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class, () -> service.calculate(ADMIN_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.PAYROLL_CALCULATION_RACE_LOST, ex.getErrorCode());
        verify(payrollLockRepository).acquireAdvisoryLock("payroll:cycle:" + WORKSPACE_ID + ":2026:8");
        // Nothing was written after losing the race.
        verify(monthlyRankRepository, never()).save(any());
        verify(payrollLockRepository, never()).save(any());
    }

    // D9 promoted finding — missing BonusConfig produces zero MonthlyBonus rows but the cycle still locks.
    @Test
    void calculate_missingBonusConfig_locksCycleWithZeroBonusRows() {
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.empty());
        when(taskRepository.sumValueByAssigneeIdForStatuses(eq(WORKSPACE_ID), anyCollection()))
                .thenReturn(List.of(projection(EDITOR_1, BigDecimal.valueOf(1000), 3L)));
        when(errorLogRepository.sumCalculatedScoreByUserIdForWorkspace(WORKSPACE_ID)).thenReturn(List.of());
        when(bonusConfigRepository.findByProfileId("profile-1")).thenReturn(Optional.empty());

        List<MonthlyBonusResponse> result = service.calculate(ADMIN_ID, WORKSPACE_ID);

        assertTrue(result.isEmpty());
        verify(monthlyBonusRepository, never()).save(any());
        verify(payrollLockRepository).save(argThat(l -> Boolean.TRUE.equals(l.getIsLocked())));
        verify(auditLogService).record(eq(WORKSPACE_ID), eq("profile-1"), eq(ADMIN_ID), eq("payroll.bonus_calculated"),
                eq("PayrollLock"), anyString());
    }

    // D8 shadow mode — every MonthlyRank row created writes rank="UNRANKED", never a real letter, even
    // when the union of completed+penalized editors would clearly grade differently.
    @Test
    void calculate_alwaysWritesUnrankedRegardlessOfComputedGrade() {
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.empty());
        when(taskRepository.sumValueByAssigneeIdForStatuses(eq(WORKSPACE_ID), anyCollection()))
                .thenReturn(List.of(projection(EDITOR_1, BigDecimal.valueOf(1000), 10L)));
        // Heavy penalty relative to task count -> RankGrader would say "D" if it were live.
        when(errorLogRepository.sumCalculatedScoreByUserIdForWorkspace(WORKSPACE_ID))
                .thenReturn(List.of(new ErrorLogRepository.UserPenaltyProjection() {
                    public String getUserId() { return EDITOR_1; }
                    public Integer getTotalPenalty() { return 50; }
                }));
        when(bonusConfigRepository.findByProfileId("profile-1")).thenReturn(Optional.empty());

        service.calculate(ADMIN_ID, WORKSPACE_ID);

        ArgumentCaptor<MonthlyRank> captor = ArgumentCaptor.forClass(MonthlyRank.class);
        verify(monthlyRankRepository).save(captor.capture());
        MonthlyRank saved = captor.getValue();
        assertEquals("UNRANKED", saved.getRank(), "D8 shadow mode — a real letter must never be written yet");
        assertNull(saved.getPayrollLockId(), "D10 — payrollLockId is NULL at createMany time");
        assertEquals(10, saved.getTotalTasks());
        assertEquals(50, saved.getTotalPenalty());
    }

    // D10 — exact create order: deleteMany -> createMany rank (payrollLockId null) -> create bonus ->
    // upsert lock LAST -> backfill payrollLockId -> audit. A test that only checks "ranks exist" would
    // pass under option (a) (leave payrollLockId null forever) too — this checks the ORDER, not just
    // the end state.
    @Test
    void calculate_ordersWritesPerD10_lockSavedAfterRankAndBonusThenBackfillThenAudit() {
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.empty());
        when(taskRepository.sumValueByAssigneeIdForStatuses(eq(WORKSPACE_ID), anyCollection()))
                .thenReturn(List.of(projection(EDITOR_1, BigDecimal.valueOf(1000), 3L)));
        when(errorLogRepository.sumCalculatedScoreByUserIdForWorkspace(WORKSPACE_ID)).thenReturn(List.of());
        BonusConfig config = BonusConfig.builder().id("cfg-1").profileId("profile-1")
                .top1Enabled(true).top1Percent(BigDecimal.TEN).build();
        when(bonusConfigRepository.findByProfileId("profile-1")).thenReturn(Optional.of(config));

        service.calculate(ADMIN_ID, WORKSPACE_ID);

        InOrder inOrder = inOrder(monthlyBonusRepository, monthlyRankRepository, payrollLockRepository, auditLogService);
        inOrder.verify(monthlyBonusRepository).deleteByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026);
        inOrder.verify(monthlyRankRepository).deleteByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026);
        inOrder.verify(monthlyRankRepository).save(any(MonthlyRank.class));
        inOrder.verify(monthlyBonusRepository).save(any(MonthlyBonus.class));
        inOrder.verify(payrollLockRepository).save(argThat(l -> Boolean.TRUE.equals(l.getIsLocked())));
        inOrder.verify(monthlyRankRepository).backfillPayrollLockId(WORKSPACE_ID, 8, 2026, "lock-1");
        inOrder.verify(auditLogService).record(eq(WORKSPACE_ID), eq("profile-1"), eq(ADMIN_ID), eq("payroll.bonus_calculated"),
                eq("PayrollLock"), eq("lock-1"));
    }

    // P7 F1 — bonus_calculated is recoverable (revert() undoes it), so its audit write is best-effort:
    // a failure here must not roll back the lock/rank/bonus rows that already saved.
    @Test
    void calculate_auditWriteThrows_stillLocksCycle() {
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.empty());
        when(taskRepository.sumValueByAssigneeIdForStatuses(eq(WORKSPACE_ID), anyCollection()))
                .thenReturn(List.of(projection(EDITOR_1, BigDecimal.valueOf(1000), 3L)));
        when(errorLogRepository.sumCalculatedScoreByUserIdForWorkspace(WORKSPACE_ID)).thenReturn(List.of());
        when(bonusConfigRepository.findByProfileId("profile-1")).thenReturn(Optional.empty());
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        assertDoesNotThrow(() -> service.calculate(ADMIN_ID, WORKSPACE_ID));

        verify(payrollLockRepository).save(argThat(l -> Boolean.TRUE.equals(l.getIsLocked())));
    }

    // Cluster 5 — revert deletes bonus+rank+lock (lock deletion IS the unlock) and audits.
    @Test
    void revert_deletesBonusRankAndLock_thenAudits() {
        service.revert(ADMIN_ID, WORKSPACE_ID);

        InOrder inOrder = inOrder(monthlyBonusRepository, monthlyRankRepository, payrollLockRepository, auditLogService);
        inOrder.verify(monthlyBonusRepository).deleteByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026);
        inOrder.verify(monthlyRankRepository).deleteByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026);
        inOrder.verify(payrollLockRepository).deleteByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID);
        inOrder.verify(auditLogService).record(WORKSPACE_ID, "profile-1", ADMIN_ID, "payroll.bonus_reverted", "Workspace", WORKSPACE_ID);
    }

    // P7 F1 — revert() ném khi audit hỏng, calculate() ngay trên thì KHÔNG. Cặp này ghim rằng ranh giới
    // đi qua GIỮA hai method của cùng một service. Luật ở javadoc AuditLogService: revert xoá cứng ba
    // bảng (bonus + rank + lock) nên chu kỳ trở lại trông y hệt chưa từng tính — mất vết — và nó nằm
    // trong @Transactional ⇒ cả hai vế đúng ⇒ để ném. Đổi từ best-effort ngày 2026-09-03.
    @Test
    void revert_auditWriteThrows_propagatesSoTheThreeDeletesRollBack() {
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        assertThrows(RuntimeException.class, () -> service.revert(ADMIN_ID, WORKSPACE_ID));

        // Cả ba lệnh xoá vẫn chạy trước khi audit ném — transaction là thứ hoàn tác chúng, không phải
        // luồng điều khiển. Ghim cả ba: nếu ai đó chuyển một trong ba ra ngoài @Transactional sau này,
        // hai cái còn lại rollback và cái đó thì không.
        verify(monthlyBonusRepository).deleteByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026);
        verify(monthlyRankRepository).deleteByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026);
        verify(payrollLockRepository).deleteByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID);
    }

    // Payments recorded in an open cycle predate "lock, then pay" — locking over them would leave PAID rows whose
    // bonus disagrees with the one about to be calculated. Refused before the advisory lock or any write.
    @Test
    void calculate_paymentsAlreadyRecorded_throwsPayrollHasPaymentsBeforeAnyWrite() {
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID)).thenReturn(Optional.empty());
        when(payrollRepository.existsByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026)).thenReturn(true);

        AppException ex = assertThrows(AppException.class, () -> service.calculate(ADMIN_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.PAYROLL_HAS_PAYMENTS, ex.getErrorCode());
        verify(payrollLockRepository, never()).acquireAdvisoryLock(anyString());
        verify(monthlyRankRepository, never()).save(any());
        verify(payrollLockRepository, never()).save(any());
    }

    // Unlocking under recorded payments would delete the bonus those rows paid out — revert them first.
    @Test
    void revert_paymentsExist_throwsPayrollHasPaymentsAndDeletesNothing() {
        when(payrollRepository.existsByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026)).thenReturn(true);

        AppException ex = assertThrows(AppException.class, () -> service.revert(ADMIN_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.PAYROLL_HAS_PAYMENTS, ex.getErrorCode());
        verify(monthlyBonusRepository, never()).deleteByWorkspaceIdAndMonthAndYear(anyString(), anyInt(), anyInt());
        verify(monthlyRankRepository, never()).deleteByWorkspaceIdAndMonthAndYear(anyString(), anyInt(), anyInt());
        verify(payrollLockRepository, never()).deleteByMonthAndYearAndWorkspaceId(anyInt(), anyInt(), anyString());
        verifyNoInteractions(auditLogService);
    }

    // The payments check runs under the same per-cycle advisory lock confirmPayment takes, so no payment can land
    // between the check and the unlock.
    @Test
    void revert_takesCycleAdvisoryLockBeforeCheckingPayments() {
        service.revert(ADMIN_ID, WORKSPACE_ID);

        InOrder inOrder = inOrder(payrollLockRepository, payrollRepository);
        inOrder.verify(payrollLockRepository).acquireAdvisoryLock("payroll:cycle:" + WORKSPACE_ID + ":2026:8");
        inOrder.verify(payrollRepository).existsByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026);
        inOrder.verify(payrollLockRepository).deleteByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID);
    }

    // getLockStatus — no PayrollLock row for the cycle yet -> "unlocked" default shape, not an error.
    @Test
    void getLockStatus_noLockRow_returnsUnlockedDefault() {
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.empty());

        PayrollLockStatusResponse response = service.getLockStatus(ADMIN_ID, WORKSPACE_ID);

        assertFalse(response.isLocked());
        assertEquals(8, response.getMonth());
        assertEquals(2026, response.getYear());
    }
}
