package xyz.hustlytasker.payroll.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import static xyz.hustlytasker.tenant.entity.WorkspaceStatus.ACTIVE;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.1, §4.5) — the entry checks every payroll route shares, replacing
 * {@code PayrollCycleResolver} (the cycle no longer lives on the workspace: a route names a {@code PayrollPeriod}).
 *
 * <ul>
 *   <li>{@link #requireWriter}: every payroll WRITE (periods, Lock/Unlock, Close, payments, adjustments) — workspace ADMIN,
 *       workspace ACTIVE, Profile ADMIN, plan write allowed, feature {@code PAYROLL_FULL}; same rule and order as the cycle
 *       writes had (AF B2 / N46, F17 E). The workspace check runs FIRST, so a foreign workspace and a random id get the same
 *       generic {@code WORKSPACE_ACCESS_DENIED} (1103) before anything workspace-specific is loaded.</li>
 *   <li>{@link #requireMember}: reads any member may make (the period list, the caller's own pay).</li>
 *   <li>{@link #requirePayrollReader}: the Salary page reads (Profile ADMIN, failures normalised to 1103 — the IDOR fix of
 *       {@code PayrollQueryServiceImpl.getPayrollData}; the plan gate stays outside so 1271 still reads as 1271).</li>
 *   <li>{@link #loadPeriod}: the period of a URL, only if it belongs to that workspace — 1603 for an unknown id AND for
 *       another workspace's (no probing).</li>
 *   <li>{@link #lockPeriod}: {@code pg_advisory_xact_lock} on {@code "payroll:period:{id}"} — Lock, Unlock, Close, payments,
 *       revert and adjustments of one period take it first, so they never interleave (plan §5 M2). Take it BEFORE
 *       {@link #loadPeriod}: the period read after the lock is the committed state, not a copy cached earlier in the
 *       transaction.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class PayrollAccessGuard {

    /** The plan feature of every payroll screen and write (all paid plans have it; LOCKED -> 1271, GRACE writes -> 1270). */
    public static final String FEATURE = "PAYROLL_FULL";

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ProfileAccessService profileAccessService;
    private final EntitlementsService entitlementsService;
    private final PayrollPeriodRepository payrollPeriodRepository;
    private final xyz.hustlytasker.task.scope.ViewScopeResolver viewScopeResolver;

    /** Every payroll write. Returns the ACTIVE workspace (its {@code profileId} is set — 1203 otherwise). */
    public Workspace requireWriter(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = loadActiveWorkspace(workspaceId);
        String profileId = profileIdOf(workspace);
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        entitlementsService.assertWriteAllowed(profileId);
        entitlementsService.requireFeature(profileId, FEATURE);
        return workspace;
    }

    /** Reads any member of the workspace may make (membership first: generic 1103 for strangers and random ids). */
    public Workspace requireMember(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        return loadActiveWorkspace(workspaceId);
    }

    /**
     * Salary-page reads: Profile ADMIN of the workspace's profile. Unresolved profile and denied profile access both become
     * the generic 1103 (a foreign-but-real workspace must look like a random id); {@code PAYROLL_FULL} is checked after,
     * outside that normalisation, so a LOCKED plan still answers 1271 (reads: GRACE passes — D6).
     *
     * <p>Round D (review finding): access is decided BEFORE the workspace's status is looked at — a stranger asking for a real
     * SUSPENDED / SOFT_DELETED workspace used to get 1109 while a random id got 1103 (an existence oracle). Now both get 1103;
     * only a Profile ADMIN learns that the workspace is not active (1109).
     */
    public Workspace requirePayrollReader(String callerUserId, String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        String profileId;
        try {
            profileId = profileIdOf(workspace);
            profileAccessService.verifyAccessIgnoringLock(callerUserId, profileId, ProfileRole.ADMIN);
        } catch (AppException e) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
        if (workspace.getStatus() != ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        viewScopeResolver.requireWorkspaceMoney(callerUserId, workspaceId);
        entitlementsService.requireFeature(profileId, FEATURE);
        return workspace;
    }

    /**
     * Round D (review finding): may this caller see payroll money of the workspace — the {@link #requirePayrollReader} rule
     * (Profile ADMIN of its profile) as a yes/no, for reads that show money only to such readers (the period list's totals).
     */
    public boolean canReadPayroll(String callerUserId, Workspace workspace) {
        if (workspace == null || workspace.getProfileId() == null) {
            return false;
        }
        try {
            profileAccessService.verifyAccessIgnoringLock(callerUserId, workspace.getProfileId(), ProfileRole.ADMIN);
            return viewScopeResolver.money(callerUserId, workspace.getId()).workspaceWide();
        } catch (AppException e) {
            return false;
        }
    }

    public Workspace loadActiveWorkspace(String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        return workspace;
    }

    /** D9: fail closed — a workspace without a profile has no payroll owner (1203), never "no bonus tiers". */
    public String profileIdOf(Workspace workspace) {
        if (workspace.getProfileId() == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        return workspace.getProfileId();
    }

    /** The period named by a URL, only within {@code workspaceId}; 1603 for unknown and foreign alike. */
    public PayrollPeriod loadPeriod(String workspaceId, String periodId) {
        if (periodId == null || periodId.isBlank()) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_NOT_FOUND);
        }
        return payrollPeriodRepository.findByIdAndWorkspaceId(periodId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_PERIOD_NOT_FOUND));
    }

    /** {@code pg_advisory_xact_lock} of one period, released at the end of the caller's transaction. */
    public void lockPeriod(String periodId) {
        payrollPeriodRepository.acquireAdvisoryLock(PayrollPeriodLocks.key(periodId));
    }
}
