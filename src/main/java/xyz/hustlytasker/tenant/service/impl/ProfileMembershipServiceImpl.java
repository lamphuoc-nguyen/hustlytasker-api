package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.audit.TenantAuditPort;
import xyz.hustlytasker.tenant.dto.response.ProfileOwnershipTransferResponse;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.ProfileMembershipService;

import java.time.LocalDateTime;
import java.util.List;

/**
 * AF Giai đoạn D (OPEN_ITEMS N48 (1)) — D2 đổi Profile role, D3 chuyển quyền sở hữu Profile.
 *
 * <h3>Vì sao D3 đụng cả WorkspaceMember (AF-12)</h3>
 * Hệ cũ ({@code transferProfileOwnershipAction}) chỉ đổi {@code ProfileAccess}, vì ở đó Profile OWNER <i>ngầm</i> là OWNER mọi
 * workspace. Java không suy như vậy: {@code WorkspaceAccessServiceImpl} chỉ đọc {@code WorkspaceMember}. Port nguyên thì chủ cũ
 * (nay Profile ADMIN) vẫn là OWNER mọi workspace mà không cấp được OWNER/ADMIN cho ai nữa (việc đó đòi Profile OWNER), còn chủ mới
 * không phải thành viên — workspace kẹt, chỉ sửa tay DB. Chủ dự án chốt Q-AF-2 = (c): workspace đi theo profile trong cùng transaction.
 *
 * <h3>Khoá và thứ tự</h3>
 * Mọi thay đổi role đi bằng CAS có điều kiện role cũ ({@link ProfileAccessRepository#casUpdateRole}), không {@code save()}: dưới
 * Read Committed, lượt thua chờ khoá hàng rồi đánh giá lại điều kiện và đếm 0 ⇒ 1344 — không thể có hai OWNER từ hai lượt chuyển
 * song song, và D2 không hạ nhầm một người vừa được D3 nâng lên OWNER. Workspace duyệt theo id tăng dần để thứ tự khoá xác định.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProfileMembershipServiceImpl implements ProfileMembershipService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");

    /** Hai role đổi qua lại được bằng D2, và cũng là hai role được nhận quyền sở hữu ở D3. */
    private static final List<ProfileRole> ADJUSTABLE_ROLES = List.of(ProfileRole.ADMIN, ProfileRole.USER);

    private final ProfileAccessRepository profileAccessRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final ProfileAccessService profileAccessService;
    private final ProfileQuotaPort profileQuotaPort;
    private final TenantAuditPort tenantAuditPort;

    @Override
    @Transactional
    public void changeMemberRole(String callerId, String profileId, String targetUserId, ProfileRole newRole) {
        // Quyền trước (generic 1102 — kể cả chặn nhân viên khi LOCKED), khoá ghi sau (D-AF-14), rồi mới tới lỗi nghiệp vụ.
        profileAccessService.verifyAccess(callerId, profileId, ProfileRole.OWNER);
        profileQuotaPort.assertWriteAllowed(profileId);

        ProfileAccess target = profileAccessRepository.findByUserIdAndProfileId(targetUserId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_MEMBER_NOT_FOUND));
        // "Chính mình" cũng rơi vào đây: người gọi đã chứng minh là OWNER, và OWNER không nằm trong ADJUSTABLE_ROLES.
        if (!ADJUSTABLE_ROLES.contains(newRole) || !ADJUSTABLE_ROLES.contains(target.getRole())) {
            throw new AppException(ErrorCode.PROFILE_ROLE_CHANGE_NOT_ALLOWED);
        }
        ProfileRole oldRole = target.getRole();
        if (oldRole == newRole) {
            return;
        }

        if (profileAccessRepository.casUpdateRole(targetUserId, profileId, List.of(oldRole), newRole) != 1) {
            throw new AppException(ErrorCode.PROFILE_MEMBERSHIP_CONFLICT);
        }

        recordProfileAudit(profileId, callerId, "profile.role_changed");
        AUDIT_LOG.info("event=PROFILE_ROLE_CHANGED profileId={} userId={} oldRole={} newRole={} by callerId={}",
                profileId, targetUserId, oldRole, newRole, callerId);
    }

    @Override
    @Transactional
    public ProfileOwnershipTransferResponse transferOwnership(String callerId, String profileId, String targetUserId) {
        profileAccessService.verifyAccess(callerId, profileId, ProfileRole.OWNER);
        profileQuotaPort.assertWriteAllowed(profileId);

        ProfileAccess target = profileAccessRepository.findByUserIdAndProfileId(targetUserId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_MEMBER_NOT_FOUND));
        if (callerId.equals(targetUserId) || !ADJUSTABLE_ROLES.contains(target.getRole())) {
            throw new AppException(ErrorCode.PROFILE_ROLE_CHANGE_NOT_ALLOWED);
        }

        // Người gọi trước, người nhận sau: hai lượt song song từ cùng một OWNER cùng xếp hàng ở hàng của người gọi. Bất kỳ vế nào đếm
        // khác 1 ⇒ ném ⇒ @Transactional huỷ cả vế đã ghi.
        if (profileAccessRepository.casUpdateRole(callerId, profileId, List.of(ProfileRole.OWNER), ProfileRole.ADMIN) != 1
                || profileAccessRepository.casUpdateRole(targetUserId, profileId, ADJUSTABLE_ROLES, ProfileRole.OWNER) != 1) {
            throw new AppException(ErrorCode.PROFILE_MEMBERSHIP_CONFLICT);
        }

        // Mọi trạng thái workspace, kể cả thùng rác: thùng rác Workspace theo quyền sở hữu workspace (P6 H9), để lại thì chủ mới không
        // khôi phục được. Workspace mà người gọi chỉ là ADMIN/MEMBER thuộc về OWNER khác — không đụng.
        List<String> ownedWorkspaceIds = workspaceMemberRepository.findByUserIdInProfile(callerId, profileId).stream()
                .filter(m -> m.getRole() == WorkspaceRole.OWNER)
                .map(WorkspaceMember::getWorkspaceId)
                .sorted()
                .toList();
        LocalDateTime now = LocalDateTime.now();
        for (String workspaceId : ownedWorkspaceIds) {
            workspaceMemberRepository.upsertOwner(targetUserId, workspaceId, now);
            workspaceMemberRepository.updateRole(callerId, workspaceId, WorkspaceRole.ADMIN);
        }

        recordProfileAudit(profileId, callerId, "profile.ownership_transferred");
        AUDIT_LOG.info("event=PROFILE_OWNERSHIP_TRANSFERRED profileId={} fromUserId={} toUserId={} workspaceIds={}",
                profileId, callerId, targetUserId, ownedWorkspaceIds);

        return ProfileOwnershipTransferResponse.builder()
                .profileId(profileId)
                .newOwnerUserId(targetUserId)
                .workspacesTransferred(ownedWorkspaceIds.size())
                .build();
    }

    /**
     * P7 F1: BỌC — vế (a) sai, hàng {@code ProfileAccess}/{@code WorkspaceMember} còn nguyên và tự kể role hiện tại (nhóm "update"
     * của bảng phân loại trong javadoc {@code AuditLogService}). Cùng khuôn {@code ProfileServiceImpl.recordProfileAudit}.
     */
    private void recordProfileAudit(String profileId, String actorUserId, String action) {
        try {
            tenantAuditPort.record(null, profileId, actorUserId, action, "Profile", profileId);
        } catch (RuntimeException e) {
            log.warn("tenant.profile.audit_write_failed action={} profileId={}", action, profileId, e);
        }
    }
}
