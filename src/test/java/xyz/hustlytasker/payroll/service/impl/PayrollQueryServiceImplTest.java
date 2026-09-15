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
import xyz.hustlytasker.payroll.dto.response.PayrollDataResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.repository.ErrorLogRepository;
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
import java.util.List;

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

    private PayrollQueryServiceImpl service;
    private Workspace workspace;

    @BeforeEach
    void setUp() {
        service = new PayrollQueryServiceImpl(payrollCycleResolver, profileAccessService, workspaceMemberRepository,
                userRepository, taskRepository, errorLogRepository, monthlyRankRepository, monthlyBonusRepository,
                payrollRepository, payrollLockRepository, entitlementsService);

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
    }
}
