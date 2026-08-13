package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.request.InviteToWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.response.AcceptInvitationResponse;
import xyz.hustlytasker.tenant.dto.response.InviteToWorkspaceResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceInvitationResponse;
import xyz.hustlytasker.tenant.entity.InvitationStatus;

import java.util.List;

public interface WorkspaceInvitationService {

    /**
     * B2 — mời 1 user (theo email/username) vào Workspace. Đây là entrypoint duy nhất chứa logic
     * mời thật (isSameProfile được tự tính bên trong, không nhận từ tham số) — vừa phục vụ endpoint
     * public độc lập `POST /workspaces/{workspaceId}/invitations`, vừa được B1 gọi lại trực tiếp
     * (không qua HTTP) sau khi B1 xác nhận workspaceId thuộc đúng profileId trong path của nó.
     */
    InviteToWorkspaceResponse inviteToWorkspace(String callerId, String workspaceId, InviteToWorkspaceRequest request);

    /**
     * B1 — alias nested-route `POST /profiles/{profileId}/workspaces/{workspaceId}/invitations`.
     * Xác nhận workspaceId thực sự thuộc profileId trong path (đúng ngữ nghĩa nested resource),
     * rồi gọi {@link #inviteToWorkspace} — không có logic mời nào lặp lại ở đây.
     */
    InviteToWorkspaceResponse inviteToWorkspaceViaProfile(String callerId, String profileId, String workspaceId, InviteToWorkspaceRequest request);

    // B3 — chỉ ADMIN+, set status=REVOKED, idempotent nếu đã REVOKED/không còn PENDING.
    void revokeInvitation(String callerId, String workspaceId, String invitationId);

    /**
     * C1 — chấp nhận lời mời. Probe-pattern lookup theo callerId, CAS PENDING->ACCEPTED chống race,
     * guard workspace ACTIVE + caller không đang là CLIENT của Profile, rồi upsert WorkspaceMember
     * + ProfileAccess. Không idempotent (gọi lại khi đã ACCEPTED nhận INVITATION_ALREADY_PROCESSED).
     */
    AcceptInvitationResponse acceptInvitation(String callerId, String invitationId);

    // C2 — cùng probe pattern C1, update status=DECLINED. Không cần CAS phức tạp như accept
    // (decline không có side-effect nào khác ngoài đổi status).
    void declineInvitation(String callerId, String invitationId);

    // C3 — danh sách lời mời PENDING và CHƯA hết hạn của caller (F0 lazy-check: lọc expiresAt > now
    // ngay trong query, không chỉ dựa vào status).
    List<WorkspaceInvitationResponse> getMyPendingInvitations(String callerId);

    /**
     * F1 — lịch sử mọi lời mời của 1 Workspace (không chỉ PENDING như C3), dùng cho ProfileMembersPanel.
     * ADMIN+ của Workspace mới xem được (cùng bậc quyền với việc mời/thu hồi lời mời — B2/B3), khác B4
     * (roster) cho phép mọi member xem. {@code statusFilter} null nghĩa là không lọc, trả mọi status.
     */
    List<WorkspaceInvitationResponse> getInvitationHistory(String callerId, String profileId, String workspaceId, InvitationStatus statusFilter);
}
