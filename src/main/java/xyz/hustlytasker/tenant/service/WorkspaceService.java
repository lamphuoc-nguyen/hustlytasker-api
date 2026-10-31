package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.response.LandingResponse;
import xyz.hustlytasker.tenant.dto.response.MarketplaceStatusResponse;
import xyz.hustlytasker.tenant.dto.response.MyWorkspaceResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceMemberResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceResponse;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.util.List;

public interface WorkspaceService {

    LandingResponse getLanding(String userId, String profileId);

    List<WorkspaceMemberResponse> getMembers(String userId, String workspaceId);

    /**
     * BG7 D1 — mọi workspace ACTIVE trong {@code profileId} mà {@code userId} là thành viên, kèm vai trò của họ, mới nhất trước.
     * Khác {@code ProfileService.getProfileWorkspaces} (mọi workspace của profile với Owner/Admin của agency) và {@link #getLanding} (chỉ một). Cần
     * ProfileAccess từ USER trở lên, profile ACTIVE, không LOCKED.
     */
    List<MyWorkspaceResponse> listMyWorkspaces(String userId, String profileId);

    void deleteWorkspace(String userId, String workspaceId);

    void restoreWorkspace(String userId, String workspaceId);

    // (rollover — POST /workspaces/{id}/rollover — removed in payroll period round A, KE-HOACH-KY-LUONG §2.7 / Q7.)

    /**
     * AF D1 (OPEN_ITEMS N48 (1)) — đổi tên Workspace (ADMIN+ của Workspace). Tên y hệt ⇒ no-op, không audit. Trùng tên ACTIVE
     * trong Profile ⇒ {@code WORKSPACE_ALREADY_EXISTS}; workspace không ACTIVE ⇒ {@code WORKSPACE_NOT_ACTIVE}; không đụng cột chu
     * kỳ (D-AF-15).
     */
    WorkspaceResponse renameWorkspace(String callerId, String workspaceId, String newName);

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
     * Workspace soft-delete). Cùng guard D3. Payroll period round A (plan §5, H2): the answer carries what the member had not
     * been paid yet ({@link xyz.hustlytasker.tenant.dto.response.RemoveMemberResponse#getUnpaidPay()}) — a warning, never a
     * refusal.
     */
    xyz.hustlytasker.tenant.dto.response.RemoveMemberResponse removeMember(String callerId, String workspaceId,
                                                                         String targetUserId);

    /**
     * Payroll period round A (plan §5, H2) — the pre-check of Remove member: what {@code targetUserId} has not been paid yet in
     * the workspace (Completed work in OPEN periods, unpaid snapshots of LOCKED/CLOSED ones, Completed tasks without a period).
     * Same access as {@link #removeMember} (workspace ADMIN+, allowed while LOCKED); the target must be a member (1117).
     */
    xyz.hustlytasker.tenant.dto.response.MemberUnpaidPayResponse memberUnpaidPay(String callerId, String workspaceId,
                                                                                String targetUserId);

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
