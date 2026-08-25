package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.response.LandingResponse;
import xyz.hustlytasker.tenant.dto.response.MarketplaceStatusResponse;
import xyz.hustlytasker.tenant.dto.response.RolloverResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceMemberResponse;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.util.List;

public interface WorkspaceService {

    LandingResponse getLanding(String userId, String profileId);

    List<WorkspaceMemberResponse> getMembers(String userId, String workspaceId);

    void deleteWorkspace(String userId, String workspaceId);

    void restoreWorkspace(String userId, String workspaceId);

    RolloverResponse rollover(String userId, String workspaceId);

    /**
     * F2: hard-delete mọi Workspace SOFT_DELETED đã hết cửa sổ khôi phục 30 ngày.
     * Trả về số lượng đã xoá thành công — dùng cho scheduler log kết quả.
     */
    int hardDeleteExpiredWorkspaces();

    /**
     * D1 — đổi role của 1 thành viên (ADMIN+ của Workspace). Chặn bằng {@code WorkspaceMemberGuard}
     * (D3) nếu target đang là OWNER duy nhất còn lại và newRole không phải OWNER.
     */
    void changeMemberRole(String callerId, String workspaceId, String targetUserId, WorkspaceRole newRole);

    /**
     * D2 — hard-delete 1 WorkspaceMember (ADMIN+ của Workspace, không có trash/restore như F02
     * Workspace soft-delete). Cùng guard D3.
     */
    void removeMember(String callerId, String workspaceId, String targetUserId);

    /**
     * D4 — caller tự rời Workspace (không yêu cầu ADMIN, chỉ cần đang là member). Cùng guard D3.
     */
    void leaveWorkspace(String callerId, String workspaceId);

    /**
     * F05 B1 — trạng thái phiên chợ hiện tại (MEMBER+). Workspace không ACTIVE cũng bị chặn, cùng lý
     * do B2 chặn (đừng để workspace trong thùng rác vẫn "báo cáo" trạng thái chợ).
     */
    MarketplaceStatusResponse getMarketplaceStatus(String userId, String workspaceId);

    /**
     * F05 B2 — bật/tắt phiên chợ (ADMIN+), nhận giá trị đích tường minh thay vì toggle mù. Trả về
     * giá trị mới sau khi ghi.
     */
    MarketplaceStatusResponse toggleMarketplace(String userId, String workspaceId, boolean open);
}
