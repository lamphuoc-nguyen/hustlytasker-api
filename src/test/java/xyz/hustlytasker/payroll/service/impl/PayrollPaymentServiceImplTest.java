package xyz.hustlytasker.payroll.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.ConfirmPaymentRequest;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollLock;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.util.PayrollCycleResolver;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F13 Giai đoạn D — pure Mockito. Covers cluster 3/4 branches owned by {@link PayrollPaymentServiceImpl}:
 * msg#33 (ADMIN guard), msg#36/#44 (cycle-locked guard on confirm AND revert), msg#37 (D4 cross-field
 * money check — the only money validation in the feature), msg#45 (revert not-found), and msg#43 ("Trust
 * msg#43" — the cycle for revert is resolved from the WORKSPACE, a client-supplied month/year is never
 * accepted since {@link ConfirmPaymentRequest}/revert's signature carries none).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayrollPaymentServiceImplTest {

    @Mock private EntitlementsService entitlementsService; // AF A2: khoá ghi/gate tính năng theo gói

    private static final String WORKSPACE_ID = "ws-1";
    private static final String ADMIN_ID = "admin-1";
    private static final String EDITOR_ID = "editor-1";

    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private PayrollCycleResolver payrollCycleResolver;
    @Mock private PayrollRepository payrollRepository;
    @Mock private PayrollLockRepository payrollLockRepository;
    @Mock private AuditLogService auditLogService;
    @Mock private xyz.hustlytasker.tenant.service.ProfileAccessService profileAccessService; // AF B2 (N46)
    @Mock private xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository workspaceMemberRepository; // AF B2 (N46 (3))

    private PayrollPaymentServiceImpl service;
    private Workspace workspace;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-08-30T10:00:00Z"), ZoneId.systemDefault());
        service = new PayrollPaymentServiceImpl(workspaceAccessService, payrollCycleResolver, payrollRepository,
                payrollLockRepository, auditLogService, clock, entitlementsService, profileAccessService, workspaceMemberRepository);
        // AF B2 (N46 (3)): confirm đòi người nhận là thành viên workspace — mọi fixture ở đây trả lương cho một thành viên thật.
        when(workspaceMemberRepository.existsByUserIdAndWorkspaceId(anyString(), eq(WORKSPACE_ID))).thenReturn(true);

        workspace = Workspace.builder().id(WORKSPACE_ID).name("Tháng 8/2026").profileId("profile-1")
                .status(WorkspaceStatus.ACTIVE).cycleMonth(8).cycleYear(2026).build();
        when(payrollCycleResolver.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(workspace);
        when(payrollCycleResolver.resolveCycle(workspace)).thenReturn(new PayrollCycleResolver.Cycle(8, 2026));
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID)).thenReturn(Optional.empty());
    }

    private ConfirmPaymentRequest request(BigDecimal base, BigDecimal bonus, BigDecimal total) {
        return ConfirmPaymentRequest.builder().userId(EDITOR_ID).baseSalary(base).bonus(bonus).totalAmount(total).build();
    }

    // msg#33 — not workspace ADMIN.
    @Test
    void confirm_notAdmin_throwsAndNeverTouchesPayroll() {
        doThrow(new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED))
                .when(workspaceAccessService).verifyAccess(ADMIN_ID, WORKSPACE_ID, WorkspaceRole.ADMIN);

        assertThrows(AppException.class, () -> service.confirm(ADMIN_ID, WORKSPACE_ID,
                request(BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN)));
        verifyNoInteractions(payrollRepository, auditLogService);
    }

    // msg#36 — cycle locked blocks confirmPayment; message tells the admin to unlock via revert bonus first.
    @Test
    void confirm_cycleLocked_throwsPayrollCycleLocked() {
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.of(PayrollLock.builder().id("lock-1").isLocked(true).build()));

        AppException ex = assertThrows(AppException.class, () -> service.confirm(ADMIN_ID, WORKSPACE_ID,
                request(BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN)));
        assertEquals(ErrorCode.PAYROLL_CYCLE_LOCKED, ex.getErrorCode());
        verifyNoInteractions(payrollRepository);
    }

    // msg#37 (D4) — total != base + bonus.
    @Test
    void confirm_totalMismatchesBasePlusBonus_throwsPayrollAmountInvalid() {
        AppException ex = assertThrows(AppException.class, () -> service.confirm(ADMIN_ID, WORKSPACE_ID,
                request(BigDecimal.valueOf(100), BigDecimal.valueOf(20), BigDecimal.valueOf(999))));
        assertEquals(ErrorCode.PAYROLL_AMOUNT_INVALID, ex.getErrorCode());
        verifyNoInteractions(payrollRepository);
    }

    // Boundary — total == base + bonus exactly passes the cross-check (scale differences must not matter,
    // BigDecimal("120.0").compareTo(BigDecimal("120")) == 0 even though .equals() would say false).
    @Test
    void confirm_totalExactlyEqualsBasePlusBonus_succeeds() {
        when(payrollRepository.findByUserIdAndMonthAndYearAndWorkspaceId(EDITOR_ID, 8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.empty());
        when(payrollRepository.save(any(Payroll.class))).thenAnswer(inv -> {
            Payroll p = inv.getArgument(0);
            if (p.getId() == null) p.setId("payroll-1");
            return p;
        });

        PayrollResponse response = service.confirm(ADMIN_ID, WORKSPACE_ID,
                request(BigDecimal.valueOf(100), BigDecimal.valueOf(20), new BigDecimal("120.00")));

        assertEquals(Payroll.STATUS_PAID, response.getStatus());
        verify(auditLogService).record(WORKSPACE_ID, "profile-1", ADMIN_ID, "payroll.payment_confirmed", "Payroll", "payroll-1");
    }

    // P7 F1 — payment_confirmed is recoverable (revert() undoes it), so its audit write is best-effort:
    // a failure here must not roll back the Payroll row that already saved.
    @Test
    void confirm_auditWriteThrows_stillSaves() {
        when(payrollRepository.findByUserIdAndMonthAndYearAndWorkspaceId(EDITOR_ID, 8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.empty());
        when(payrollRepository.save(any(Payroll.class))).thenAnswer(inv -> {
            Payroll p = inv.getArgument(0);
            if (p.getId() == null) p.setId("payroll-1");
            return p;
        });
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        PayrollResponse response = assertDoesNotThrow(() -> service.confirm(ADMIN_ID, WORKSPACE_ID,
                request(BigDecimal.valueOf(100), BigDecimal.valueOf(20), new BigDecimal("120.00"))));

        assertEquals(Payroll.STATUS_PAID, response.getStatus());
    }

    // msg#44 — revert also blocked while the cycle is locked ("chống gian lận inflate bonus").
    @Test
    void revert_cycleLocked_throwsPayrollCycleLocked() {
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.of(PayrollLock.builder().id("lock-1").isLocked(true).build()));

        AppException ex = assertThrows(AppException.class, () -> service.revert(ADMIN_ID, WORKSPACE_ID, EDITOR_ID));
        assertEquals(ErrorCode.PAYROLL_CYCLE_LOCKED, ex.getErrorCode());
        verify(payrollRepository, never()).delete(any());
    }

    // msg#45 — no Payroll row to revert.
    @Test
    void revert_noPayrollRow_throwsPayrollPaymentNotFound() {
        when(payrollRepository.findByUserIdAndMonthAndYearAndWorkspaceId(EDITOR_ID, 8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.empty());

        AppException ex = assertThrows(AppException.class, () -> service.revert(ADMIN_ID, WORKSPACE_ID, EDITOR_ID));
        assertEquals(ErrorCode.PAYROLL_PAYMENT_NOT_FOUND, ex.getErrorCode());
    }

    // msg#46 — hard delete, then audit renamed away from the diagram's "payroll.unlocked".
    @Test
    void revert_existingRow_hardDeletesAndAudits() {
        Payroll payroll = Payroll.builder().id("payroll-1").userId(EDITOR_ID).workspaceId(WORKSPACE_ID)
                .month(8).year(2026).baseSalary(BigDecimal.TEN).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.TEN)
                .status(Payroll.STATUS_PAID).build();
        when(payrollRepository.findByUserIdAndMonthAndYearAndWorkspaceId(EDITOR_ID, 8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.of(payroll));

        service.revert(ADMIN_ID, WORKSPACE_ID, EDITOR_ID);

        verify(payrollRepository).delete(payroll);
        verify(auditLogService).record(WORKSPACE_ID, "profile-1", ADMIN_ID, "payroll.payment_reverted", "Payroll", "payroll-1");
    }

    // P7 F1 — revert() ném khi audit hỏng, và confirm() ngay dưới thì KHÔNG. Hai test này phải đọc
    // cùng nhau: chúng ghim rằng ranh giới đi qua GIỮA hai method của cùng một service, không phải giữa
    // hai module. Luật ở javadoc AuditLogService: revert xoá cứng hàng Payroll (vắng mặt = UNPAID, mất
    // vết) và nằm trong @Transactional ⇒ cả hai vế đúng ⇒ để ném. Đổi từ best-effort ngày 2026-09-03.
    @Test
    void revert_auditWriteThrows_propagatesSoTheDeleteRollsBack() {
        Payroll payroll = Payroll.builder().id("payroll-1").userId(EDITOR_ID).workspaceId(WORKSPACE_ID)
                .month(8).year(2026).baseSalary(BigDecimal.TEN).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.TEN)
                .status(Payroll.STATUS_PAID).build();
        when(payrollRepository.findByUserIdAndMonthAndYearAndWorkspaceId(EDITOR_ID, 8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.of(payroll));
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());

        assertThrows(RuntimeException.class, () -> service.revert(ADMIN_ID, WORKSPACE_ID, EDITOR_ID));

        // Lệnh delete VẪN chạy — nó bị rollback bởi transaction, không bởi luồng điều khiển. Đó chính là
        // lý do vế (b) của luật đòi @Transactional: không có nó, dòng verify này là toàn bộ sự thật và
        // hàng đã biến mất vĩnh viễn.
        verify(payrollRepository).delete(payroll);
    }

    // msg#43 "Trust msg#43" — revert's signature takes no month/year; the cycle always comes from the
    // workspace via payrollCycleResolver, never from caller input (there is no such input to take).
    @Test
    void revert_alwaysResolvesCycleFromWorkspaceNotFromCaller() {
        when(payrollRepository.findByUserIdAndMonthAndYearAndWorkspaceId(EDITOR_ID, 8, 2026, WORKSPACE_ID))
                .thenReturn(Optional.empty());

        assertThrows(AppException.class, () -> service.revert(ADMIN_ID, WORKSPACE_ID, EDITOR_ID));

        verify(payrollCycleResolver).resolveCycle(workspace);
    }
}
