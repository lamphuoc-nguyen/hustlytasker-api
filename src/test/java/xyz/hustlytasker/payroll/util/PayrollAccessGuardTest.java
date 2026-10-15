package xyz.hustlytasker.payroll.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Round D (review findings, permissions lens) — {@link PayrollAccessGuard#requirePayrollReader} decides access BEFORE it looks
 * at the workspace's status (a stranger gets the same 1103 for a real suspended workspace and a random id — no existence
 * oracle), and {@link PayrollAccessGuard#canReadPayroll} is that rule as a yes/no for reads that show money only to readers.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayrollAccessGuardTest {

    private static final String PROFILE = "profile-1";

    @Mock private WorkspaceRepository workspaceRepository;
    @Mock private WorkspaceAccessService workspaceAccessService;
    @Mock private ProfileAccessService profileAccessService;
    @Mock private EntitlementsService entitlementsService;
    @Mock private PayrollPeriodRepository payrollPeriodRepository;
    @Mock private xyz.hustlytasker.task.scope.ViewScopeResolver viewScopeResolver;

    private PayrollAccessGuard guard;

    @BeforeEach
    void setUp() {
        guard = new PayrollAccessGuard(workspaceRepository, workspaceAccessService, profileAccessService, entitlementsService,
                payrollPeriodRepository, viewScopeResolver);
        when(viewScopeResolver.money(anyString(), anyString())).thenAnswer(inv ->
                xyz.hustlytasker.task.scope.MoneyVisibility.workspace(inv.getArgument(0)));
        doThrow(new AppException(ErrorCode.PROFILE_ACCESS_DENIED)).when(profileAccessService)
                .verifyAccessIgnoringLock("stranger", PROFILE, ProfileRole.ADMIN);
    }

    private Workspace workspace(String id, WorkspaceStatus status) {
        Workspace w = Workspace.builder().id(id).profileId(PROFILE).status(status).build();
        when(workspaceRepository.findById(id)).thenReturn(Optional.of(w));
        return w;
    }

    @Test
    void aStrangerGetsTheSame1103ForASuspendedWorkspaceAndForARandomId() {
        workspace("ws-suspended", WorkspaceStatus.SUSPENDED);
        workspace("ws-deleted", WorkspaceStatus.SOFT_DELETED);
        when(workspaceRepository.findById("random")).thenReturn(Optional.empty());

        for (String id : new String[] {"ws-suspended", "ws-deleted", "random"}) {
            AppException e = assertThrows(AppException.class, () -> guard.requirePayrollReader("stranger", id));
            assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, e.getErrorCode(), id);
            assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED.getMessage(), e.getMessage(), id);
        }
        verify(entitlementsService, never()).requireFeature(anyString(), anyString());
    }

    @Test
    void aProfileAdminLearnsThatTheWorkspaceIsNotActive_andAnActiveOneIsRead() {
        workspace("ws-suspended", WorkspaceStatus.SUSPENDED);
        Workspace active = workspace("ws-active", WorkspaceStatus.ACTIVE);

        assertEquals(ErrorCode.WORKSPACE_NOT_ACTIVE,
                assertThrows(AppException.class, () -> guard.requirePayrollReader("owner", "ws-suspended")).getErrorCode());
        assertSame(active, guard.requirePayrollReader("owner", "ws-active"));
        verify(entitlementsService).requireFeature(PROFILE, PayrollAccessGuard.FEATURE);
    }

    @Test
    void aWorkspaceWithoutAProfileIs1103_forEveryone() {
        Workspace w = Workspace.builder().id("ws-orphan").status(WorkspaceStatus.ACTIVE).build();
        when(workspaceRepository.findById("ws-orphan")).thenReturn(Optional.of(w));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED,
                assertThrows(AppException.class, () -> guard.requirePayrollReader("owner", "ws-orphan")).getErrorCode());
    }

    @Test
    void canReadPayroll_isTheProfileAdminRule_asAYesNo() {
        Workspace active = workspace("ws-active", WorkspaceStatus.ACTIVE);
        assertTrue(guard.canReadPayroll("owner", active));
        assertFalse(guard.canReadPayroll("stranger", active));
        assertFalse(guard.canReadPayroll("owner", Workspace.builder().id("x").build()));
        assertFalse(guard.canReadPayroll("owner", null));
    }

    @Test
    void moneyRevocationAlsoHidesPayrollTotalsAndRefusesSalaryReads() {
        Workspace active = workspace("ws-active", WorkspaceStatus.ACTIVE);
        when(viewScopeResolver.money("supervisor", "ws-active")).thenReturn(
                xyz.hustlytasker.task.scope.MoneyVisibility.none("supervisor"));
        doThrow(new AppException(ErrorCode.VIEW_NOT_PERMITTED)).when(viewScopeResolver)
                .requireWorkspaceMoney("supervisor", "ws-active");
        assertFalse(guard.canReadPayroll("supervisor", active));
        assertEquals(ErrorCode.VIEW_NOT_PERMITTED,
                assertThrows(AppException.class, () -> guard.requirePayrollReader("supervisor", "ws-active")).getErrorCode());
    }
}
