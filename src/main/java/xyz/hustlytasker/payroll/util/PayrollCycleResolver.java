package xyz.hustlytasker.payroll.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import static xyz.hustlytasker.tenant.entity.WorkspaceStatus.ACTIVE;

/**
 * Shared entry-point resolution for every F13 endpoint — cùng khuôn {@code TaskServiceImpl.loadActiveWorkspace}.
 *
 * <p>{@code resolveCycle}/{@code resolveProfileId} là hai nhánh §5 diagram không vẽ: cột
 * {@code cycleMonth}/{@code cycleYear} và {@code profileId} của {@code Workspace} đều nullable
 * (§0 schema-facts). Đọc {@code cycleMonth}/{@code cycleYear}, KHÔNG parse {@code workspace.name}
 * — {@code extractPayrollCycle} đã bị V4 thay thế (§0), không được dựng lại.
 */
@Component
@RequiredArgsConstructor
public class PayrollCycleResolver {

    private static final String ADVISORY_LOCK_PREFIX = "payroll:cycle:";

    private final WorkspaceRepository workspaceRepository;

    /**
     * Key for {@code PayrollLockRepository.acquireAdvisoryLock} — one per workspace cycle. Calculate/revert bonus
     * and confirmPayment all take it, so locking/unlocking a cycle and writing a payment never interleave.
     */
    public static String advisoryLockKey(String workspaceId, Cycle cycle) {
        return ADVISORY_LOCK_PREFIX + workspaceId + ":" + cycle.year() + ":" + cycle.month();
    }

    public Workspace loadActiveWorkspace(String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        return workspace;
    }

    public Cycle resolveCycle(Workspace workspace) {
        if (workspace.getCycleMonth() == null || workspace.getCycleYear() == null) {
            throw new AppException(ErrorCode.PAYROLL_CYCLE_UNRESOLVED);
        }
        return new Cycle(workspace.getCycleMonth(), workspace.getCycleYear());
    }

    // D9: fail closed thay vì coi "không có profile" là "không có bonus config, thưởng 0%".
    public String resolveProfileId(Workspace workspace) {
        if (workspace.getProfileId() == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        return workspace.getProfileId();
    }

    public record Cycle(Integer month, Integer year) {
    }
}
