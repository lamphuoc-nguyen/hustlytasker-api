package xyz.hustlytasker.tenant.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

/**
 * F02-3: a bounded number of active storage contexts per owner in a Profile (now 50 root folders),
 * không phải guard riêng của rollover. Trước khi sửa, nó chỉ enforce ở E1 rollover — chạm trần rồi
 * chỉ cần đổi sang {@code POST /api/v1/profiles/{profileId}/workspaces} là tạo tiếp được (rate
 * limit 20/giờ giới hạn tốc độ, không giới hạn tổng số). Đặt ở đây để cả 2 path tạo Workspace dùng
 * chung đúng 1 chỗ.
 */
@Component
@RequiredArgsConstructor
public class WorkspaceLimitGuard {

    // 2026-10-16: these storage scopes now appear as root folders; retain enough for several years of monthly work.
    // Same bounded limit as the existing brand-group folders, without merging any permission or payroll contexts.
    public static final int MAX_OWNED_ACTIVE_WORKSPACES_PER_PROFILE = 50;

    private final WorkspaceMemberRepository workspaceMemberRepository;

    /** Ném {@code WORKSPACE_LIMIT_REACHED} nếu tạo thêm 1 Workspace nữa sẽ vượt trần. */
    public void ensureCanOwnAnother(String userId, String profileId) {
        long ownedActiveCount = workspaceMemberRepository.countByUserIdAndRoleInProfileWithWorkspaceStatus(
                userId, WorkspaceRole.OWNER, profileId, WorkspaceStatus.ACTIVE);
        if (ownedActiveCount >= MAX_OWNED_ACTIVE_WORKSPACES_PER_PROFILE) {
            throw new AppException(ErrorCode.WORKSPACE_LIMIT_REACHED);
        }
    }
}
