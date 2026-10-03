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
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRateService;
import xyz.hustlytasker.common.fx.FxRates;
import xyz.hustlytasker.payroll.dto.response.PayrollDataResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.repository.ErrorLogRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.util.PayrollCycleResolver;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F13 Giai đoạn D — pure Mockito. Covers cluster 1's guard (msg#2, profile-ADMIN, D9) and, specifically,
 * the IDOR-ordering fix made alongside this test: {@link PayrollQueryServiceImpl#getPayrollData} must
 * normalize BOTH "workspace has no resolvable profile" (PAYROLL_PROFILE_UNRESOLVED) and "caller isn't
 * that profile's admin" (PROFILE_ACCESS_DENIED) into the SAME generic WORKSPACE_ACCESS_DENIED a random
 * UUID already gets from {@code loadActiveWorkspace} — otherwise a caller with zero relationship to the
 * workspace can fingerprint its existence/configuration purely from which error code comes back.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayrollQueryServiceImplTest {

    @Mock private EntitlementsService entitlementsService; // AF A2: khoá ghi/gate tính năng theo gói

    private static final String WORKSPACE_ID = "ws-1";
    private static final String CALLER_ID = "caller-1";

    @Mock private PayrollCycleResolver payrollCycleResolver;
    @Mock private ProfileAccessService profileAccessService;
    @Mock private WorkspaceMemberRepository workspaceMemberRepository;
    @Mock private UserRepository userRepository;
    @Mock private TaskRepository taskRepository;
    @Mock private ErrorLogRepository errorLogRepository;
    @Mock private MonthlyRankRepository monthlyRankRepository;
    @Mock private MonthlyBonusRepository monthlyBonusRepository;
    @Mock private PayrollRepository payrollRepository;
    @Mock private PayrollLockRepository payrollLockRepository;
    @Mock private PayoutCurrencyRepository payoutCurrencyRepository; // V65
    @Mock private FxRateService fxRateService;

    private PayrollQueryServiceImpl service;
    private Workspace workspace;

    @BeforeEach
    void setUp() {
        service = new PayrollQueryServiceImpl(payrollCycleResolver, profileAccessService, workspaceMemberRepository,
                userRepository, taskRepository, errorLogRepository, monthlyRankRepository, monthlyBonusRepository,
                payrollRepository, payrollLockRepository, entitlementsService, payoutCurrencyRepository, fxRateService);
        when(fxRateService.current()).thenReturn(new FxRates(
                Map.of(BillingCurrency.USD, new BigDecimal("25000")), Instant.parse("2026-08-30T09:00:00Z"), true));

        workspace = Workspace.builder().id(WORKSPACE_ID).name("Tháng 8/2026").profileId("profile-1")
                .status(WorkspaceStatus.ACTIVE).cycleMonth(8).cycleYear(2026).build();
        when(payrollCycleResolver.loadActiveWorkspace(WORKSPACE_ID)).thenReturn(workspace);
        when(payrollCycleResolver.resolveCycle(workspace)).thenReturn(new PayrollCycleResolver.Cycle(8, 2026));
    }

    // GET /users/me/payroll — the caller's own PAID rows only, in the repository's newest-first order, with no
    // profile/workspace guard involved (the id comes from the security context, so there's nothing to authorize).
    @Test
    void getMyPayrollHistory_returnsCallersPaidRowsInRepositoryOrder() {
        Payroll august = Payroll.builder().id("p-aug").userId(CALLER_ID).workspaceId(WORKSPACE_ID).month(8).year(2026)
                .baseSalary(BigDecimal.valueOf(900)).bonus(BigDecimal.valueOf(100)).totalAmount(BigDecimal.valueOf(1000))
                .status(Payroll.STATUS_PAID).build();
        Payroll july = Payroll.builder().id("p-jul").userId(CALLER_ID).workspaceId("ws-0").month(7).year(2026)
                .baseSalary(BigDecimal.valueOf(800)).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.valueOf(800))
                .status(Payroll.STATUS_PAID).build();
        Payroll notPaid = Payroll.builder().id("p-unpaid").userId(CALLER_ID).workspaceId(WORKSPACE_ID).month(6).year(2026)
                .baseSalary(BigDecimal.TEN).bonus(BigDecimal.ZERO).totalAmount(BigDecimal.TEN)
                .status(Payroll.STATUS_UNPAID).build();
        when(payrollRepository.findByUserIdOrderByYearDescMonthDesc(CALLER_ID)).thenReturn(List.of(august, july, notPaid));

        List<PayrollResponse> history = service.getMyPayrollHistory(CALLER_ID);

        assertEquals(List.of("p-aug", "p-jul"), history.stream().map(PayrollResponse::getId).toList());
        assertEquals(0, BigDecimal.valueOf(1000).compareTo(history.get(0).getTotalAmount()));
        verifyNoInteractions(profileAccessService);
    }

    // IDOR fix — workspace exists, but has no profile assigned. Caller (even a legitimate one — there's
    // no profile to be admin OF) must see the same generic denial an outsider would, not a distinct code
    // that confirms "this workspace exists and is missing its profile link".
    @Test
    void getPayrollData_profileUnresolved_normalizedToWorkspaceAccessDenied() {
        when(payrollCycleResolver.resolveProfileId(workspace))
                .thenThrow(new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED));

        AppException ex = assertThrows(AppException.class, () -> service.getPayrollData(CALLER_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, ex.getErrorCode());
    }

    // IDOR fix — workspace exists with a resolved profile, but the caller isn't that profile's admin.
    // Must be indistinguishable from the profile-unresolved case and from a random UUID.
    @Test
    void getPayrollData_notProfileAdmin_normalizedToWorkspaceAccessDenied() {
        when(payrollCycleResolver.resolveProfileId(workspace)).thenReturn("profile-1");
        doThrow(new AppException(ErrorCode.PROFILE_ACCESS_DENIED))
                // AF A3 allowlist (Q-AF-7 = (b)): guard trong vòng try đổi sang IgnoringLock; khoá LOCKED do requireFeature phía sau trả 1271.
                .when(profileAccessService).verifyAccessIgnoringLock(CALLER_ID, "profile-1", ProfileRole.ADMIN);

        AppException ex = assertThrows(AppException.class, () -> service.getPayrollData(CALLER_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, ex.getErrorCode());
    }

    // Happy path — composed read returns one row per WorkspaceMember, values defaulted where no
    // task/bonus/payroll/rank row exists yet for that editor this cycle.
    @Test
    void getPayrollData_admin_returnsComposedRowPerMember() {
        when(payrollCycleResolver.resolveProfileId(workspace)).thenReturn("profile-1");
        WorkspaceMember member = WorkspaceMember.builder().userId("editor-1").workspaceId(WORKSPACE_ID)
                .role(WorkspaceRole.MEMBER).build();
        when(workspaceMemberRepository.findByWorkspaceId(WORKSPACE_ID)).thenReturn(List.of(member));
        User user = User.builder().id("editor-1").username("editor1").role(UserRole.USER).sessionVersion(0).build();
        when(userRepository.findAllById(List.of("editor-1"))).thenReturn(List.of(user));
        when(taskRepository.sumValueByAssigneeIdForStatuses(eq(WORKSPACE_ID), anyCollection())).thenReturn(List.of());
        when(errorLogRepository.sumCalculatedScoreByUserIdForWorkspace(WORKSPACE_ID)).thenReturn(List.of());
        when(monthlyRankRepository.findByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026)).thenReturn(List.of());
        when(monthlyBonusRepository.findByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026)).thenReturn(List.of());
        when(payrollRepository.findByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026)).thenReturn(List.of());
        when(payrollLockRepository.findByMonthAndYearAndWorkspaceId(8, 2026, WORKSPACE_ID)).thenReturn(java.util.Optional.empty());

        PayrollDataResponse response = service.getPayrollData(CALLER_ID, WORKSPACE_ID);

        assertEquals(1, response.getEditors().size());
        assertEquals("editor-1", response.getEditors().get(0).getUserId());
        assertNull(response.getEditors().get(0).getBonus());
        assertNull(response.getEditors().get(0).getPaymentStatus(), "no Payroll row -> absence-is-UNPAID, per state diagram");
        assertFalse(response.getLockStatus().isLocked());
        assertEquals("VND", response.getEditors().get(0).getPayoutCurrency(), "no PayoutCurrency row -> paid in dong");
    }

    // V65 — a member paid in dollars: tasks agreed in dollars add up as agreed ($40 + $60), the dong-priced task and
    // the bonus are converted at today's rate (500,000 ₫ and 250,000 ₫ at 25,000 = $20 and $10).
    @Test
    void getPayrollData_payoutCurrency_countsAgreedAmountsAndConvertsTheRest() {
        when(payrollCycleResolver.resolveProfileId(workspace)).thenReturn("profile-1");
        when(workspaceMemberRepository.findByWorkspaceId(WORKSPACE_ID)).thenReturn(List.of(
                WorkspaceMember.builder().userId("editor-1").workspaceId(WORKSPACE_ID).role(WorkspaceRole.MEMBER).build()));
        when(userRepository.findAllById(List.of("editor-1"))).thenReturn(List.of());
        when(payoutCurrencyRepository.findByWorkspaceId(WORKSPACE_ID)).thenReturn(List.of(
                PayoutCurrency.builder().id("pc-1").workspaceId(WORKSPACE_ID).userId("editor-1").currency("USD").build()));
        when(taskRepository.sumValueByAssigneeIdForStatuses(eq(WORKSPACE_ID), anyCollection())).thenReturn(List.of());
        when(taskRepository.sumPayByAssigneeIdAndCurrencyForStatuses(eq(WORKSPACE_ID), anyCollection())).thenReturn(List.of(
                pay("editor-1", "USD", "2600000", "100", "0"),
                pay("editor-1", "VND", "500000", "500000", "0")));
        when(monthlyBonusRepository.findByWorkspaceIdAndMonthAndYear(WORKSPACE_ID, 8, 2026)).thenReturn(List.of(
                MonthlyBonus.builder().id("b-1").userId("editor-1").workspaceId(WORKSPACE_ID).month(8).year(2026)
                        .rank(1).bonusAmount(new BigDecimal("250000")).build()));

        PayrollDataResponse.EditorRow row = service.getPayrollData(CALLER_ID, WORKSPACE_ID).getEditors().get(0);

        assertEquals("USD", row.getPayoutCurrency());
        assertEquals(0, new BigDecimal("25000").compareTo(row.getPayoutRate()));
        assertEquals(0, new BigDecimal("120.00").compareTo(row.getCompletedPayout()));
        assertEquals(0, new BigDecimal("10.00").compareTo(row.getBonusPayout()));
    }

    // Spec v2 §4 / R10 / Q4 (W1-B, replaces F13 D2): pending pay is TaskStatusCatalog.PENDING_PAY — Quá hạn is NOT pending
    // (it used to be), Hoàn tất is the completed figure — in dong and in the payout currency alike.
    @Test
    void getPayrollData_pendingPayIsThePendingPaySet_withoutOverdue_Q4() {
        when(payrollCycleResolver.resolveProfileId(workspace)).thenReturn("profile-1");
        when(workspaceMemberRepository.findByWorkspaceId(WORKSPACE_ID)).thenReturn(List.of());
        when(taskRepository.sumValueByAssigneeIdForStatuses(eq(WORKSPACE_ID), anyCollection())).thenReturn(List.of());
        when(taskRepository.sumPayByAssigneeIdAndCurrencyForStatuses(eq(WORKSPACE_ID), anyCollection())).thenReturn(List.of());

        service.getPayrollData(CALLER_ID, WORKSPACE_ID);

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Collection<String>> dong = org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(taskRepository, times(2)).sumValueByAssigneeIdForStatuses(eq(WORKSPACE_ID), dong.capture());
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Collection<String>> payout = org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(taskRepository, times(2)).sumPayByAssigneeIdAndCurrencyForStatuses(eq(WORKSPACE_ID), payout.capture());
        for (List<java.util.Collection<String>> sets : List.of(dong.getAllValues(), payout.getAllValues())) {
            assertEquals(xyz.hustlytasker.task.util.TaskStatusCatalog.SALARY_COMPLETED, sets.get(0));
            assertEquals(xyz.hustlytasker.task.util.TaskStatusCatalog.PENDING_PAY, sets.get(1));
            assertFalse(sets.get(1).contains(xyz.hustlytasker.task.util.TaskStatusCatalog.OVERDUE), "Q4: Quá hạn is not pending pay");
        }
    }

    private static TaskRepository.AssigneePayByCurrencyProjection pay(String assigneeId, String currency, String value,
                                                                      String amount, String valueWithoutAmount) {
        return new TaskRepository.AssigneePayByCurrencyProjection() {
            public String getAssigneeId() { return assigneeId; }
            public String getEditorCurrency() { return currency; }
            public BigDecimal getTotalValue() { return new BigDecimal(value); }
            public BigDecimal getTotalAmount() { return new BigDecimal(amount); }
            public BigDecimal getValueWithoutAmount() { return new BigDecimal(valueWithoutAmount); }
        };
    }
}
