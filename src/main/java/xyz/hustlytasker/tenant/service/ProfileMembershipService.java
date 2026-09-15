package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.response.ProfileOwnershipTransferResponse;
import xyz.hustlytasker.tenant.entity.ProfileRole;

/**
 * AF Giai đoạn D (OPEN_ITEMS N48 (1)) — quản lý thành viên cấp Profile mà hệ cũ đang dùng ({@code profile-member-actions.ts}).
 * Gỡ thành viên khỏi profile vẫn là E4 của {@link CrossTeamAccessService}.
 */
public interface ProfileMembershipService {

    /**
     * AF D2 — đổi role của một thành viên Profile. Chỉ Profile OWNER; chỉ giữa ADMIN và USER (OWNER/CLIENT/chính mình ⇒ 1343);
     * cùng role ⇒ no-op. Không đụng {@code WorkspaceMember} và không reset {@code grantedAt} (D-AF-13).
     */
    void changeMemberRole(String callerId, String profileId, String targetUserId, ProfileRole newRole);

    /**
     * AF D3 — chuyển quyền sở hữu Profile cho một thành viên ADMIN/USER, trong MỘT transaction: người gọi xuống ADMIN, người nhận
     * thành OWNER, và mọi workspace người gọi đang là OWNER (mọi trạng thái) đổi chủ theo (Q-AF-2 (c), AF-12). Không kiểm trần 10
     * workspace sở hữu và không kiểm ghế (D-AF-12).
     */
    ProfileOwnershipTransferResponse transferOwnership(String callerId, String profileId, String targetUserId);
}
