package xyz.hustlytasker.finance.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import static xyz.hustlytasker.tenant.entity.WorkspaceStatus.ACTIVE;

/**
 * Giai đoạn C — resolve {@code Workspace -> profileId} cho mọi endpoint {@code finance} cần đọc/ghi
 * {@code BillingProfile} (Profile-scoped, không có {@code workspaceId} — xem checklist §0 bảng schema
 * facts). Cùng khuôn {@code PayrollCycleResolver.loadActiveWorkspace}/{@code resolveProfileId} của F13,
 * bỏ phần cycle-specific finance không cần. {@code PAYROLL_PROFILE_UNRESOLVED} tái dùng nguyên trạng theo
 * quyết định Giai đoạn B — không đổi tên module-neutral (F14 checklist §1 D2's bullet).
 */
@Component
@RequiredArgsConstructor
public class FinanceProfileResolver {

    private final WorkspaceRepository workspaceRepository;

    public Workspace loadActiveWorkspace(String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        return workspace;
    }

    public String resolveProfileId(Workspace workspace) {
        if (workspace.getProfileId() == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        return workspace.getProfileId();
    }

    public String resolveProfileId(String workspaceId) {
        return resolveProfileId(loadActiveWorkspace(workspaceId));
    }
}
