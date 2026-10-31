package xyz.hustlytasker.tenant.service.impl;

import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.dto.response.ProfileAccessRequestResponse;
import xyz.hustlytasker.tenant.entity.AccessRequestStatus;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileAccessRequest;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.ProfileStatus;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileAccessRequestRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.CrossTeamAccessService;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.util.ProfileMemberGuard;
import xyz.hustlytasker.tenant.util.WorkspaceMemberGuard;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CrossTeamAccessServiceImpl implements CrossTeamAccessService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");
    private static final int MAX_PENDING_CROSS_TEAM_REQUESTS = 5;

    private final ProfileAccessRequestRepository profileAccessRequestRepository;
    private final ProfileAccessRepository profileAccessRepository;
    private final ProfileRepository profileRepository;
    private final ProfileAccessService profileAccessService;
    private final ProfileMemberGuard profileMemberGuard;
    private final ProfileQuotaPort profileQuotaPort;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceMemberGuard workspaceMemberGuard;
    private final WorkspaceInvitationRepository workspaceInvitationRepository;
    private final xyz.hustlytasker.tenant.repository.ProfileInvitationRepository profileInvitationRepository;
    private final UserRepository userRepository;

    @Override
    @Transactional
    public ProfileAccessRequestResponse requestCrossTeamAccess(String callerId, String targetProfileId) {
        // Bước 1: caller phải đang là OWNER/ADMIN của ít nhất 1 Profile (team gốc "bảo lãnh") —
        // tự-phục-vụ, entity không có cột "originProfileId" nên đây là cách duy nhất kiểm tra được
        // mà không cần thêm field mới (xem ghi chú Giai đoạn E).
        ensureCallerIsSeniorSomewhere(callerId);

        // F03-6: trả CROSS_TEAM_ACCESS_DENIED (không phải PROFILE_NOT_FOUND) khi Profile không tồn
        // tại — nếu không, bất kỳ user senior nào cũng dò được profileId nào có thật, lệch chuẩn
        // IDOR-generic mà chính E2/E3 cố ý theo (xem ghi chú của CROSS_TEAM_ACCESS_DENIED).
        //
        // P6 C8 (2026-09-04): + status=ACTIVE. Không xin được quyền vào một Profile đang nằm trong
        // thùng rác. ⚠️ Ở ĐÂY KHÔNG dùng mã riêng PROFILE_SOFT_DELETED (1227) như bốn call site kia —
        // caller theo định nghĩa CHƯA có ProfileAccess vào profile này, nên một mã riêng sẽ dựng lại
        // đúng oracle dò profileId mà F03-6 vừa gỡ đi. "Trong thùng rác" và "không tồn tại" phải
        // không phân biệt được từ ngoài.
        if (!profileRepository.existsByIdAndStatus(targetProfileId, ProfileStatus.ACTIVE)) {
            throw new AppException(ErrorCode.CROSS_TEAM_ACCESS_DENIED);
        }

        // Bước 2: tìm dòng hiện có cho cặp (userId, targetProfileId) — unique constraint DB không có
        // cột status (A8), chỉ 1 dòng tồn tại suốt vòng đời cho mỗi cặp.
        Optional<ProfileAccessRequest> existingOpt = profileAccessRequestRepository.findByUserIdAndTargetProfileId(callerId, targetProfileId);
        if (existingOpt.isPresent() && existingOpt.get().getStatus() == AccessRequestStatus.PENDING) {
            throw new AppException(ErrorCode.CROSS_TEAM_REQUEST_DUPLICATE);
        }

        // Bước 3: giới hạn 5 request đang PENDING (toàn hệ thống, không riêng targetProfileId này).
        if (profileAccessRequestRepository.countByUserIdAndStatus(callerId, AccessRequestStatus.PENDING) >= MAX_PENDING_CROSS_TEAM_REQUESTS) {
            throw new AppException(ErrorCode.CROSS_TEAM_REQUEST_LIMIT_REACHED);
        }

        ProfileAccessRequest request;
        try {
            if (existingOpt.isPresent()) {
                // Bước 4a: update-in-place dòng cũ (APPROVED/REJECTED) về lại PENDING — không create()
                // dòng mới, vì unique constraint (userId, targetProfileId) sẽ từ chối ngay.
                request = existingOpt.get();
                request.setStatus(AccessRequestStatus.PENDING);
                request.setRequestedById(callerId);
                request.setApprovedById(null);
                request = profileAccessRequestRepository.saveAndFlush(request);
            } else {
                // Bước 4b: hoàn toàn chưa có dòng nào cho cặp này.
                request = profileAccessRequestRepository.saveAndFlush(ProfileAccessRequest.builder()
                        .userId(callerId)
                        .targetProfileId(targetProfileId)
                        .requestedById(callerId)
                        .status(AccessRequestStatus.PENDING)
                        .build());
            }
        } catch (DataIntegrityViolationException e) {
            // Backstop DB-level cho race giữa bước 2 (đọc) và đây (ghi) — cùng pattern B2 bước 9.
            throw new AppException(ErrorCode.CROSS_TEAM_REQUEST_DUPLICATE);
        }

        AUDIT_LOG.info("event=CROSS_TEAM_REQUESTED userId={} targetProfileId={}", callerId, targetProfileId);

        return ProfileAccessRequestResponse.fromEntity(request);
    }

    @Override
    @Transactional
    public void approveCrossTeamAccess(String approverId, String requestId) {
        ProfileAccessRequest request = loadAuthorizedRequest(approverId, requestId);

        // Business info hợp lệ để lộ cho approver (đã xác nhận có quyền duyệt request thật ở bước trên).
        if (request.getStatus() != AccessRequestStatus.PENDING) {
            throw new AppException(ErrorCode.CROSS_TEAM_REQUEST_ALREADY_PROCESSED);
        }

        request.setStatus(AccessRequestStatus.APPROVED);
        request.setApprovedById(approverId);
        profileAccessRequestRepository.save(request);

        upsertProfileAccess(request.getUserId(), request.getTargetProfileId());

        AUDIT_LOG.info("event=CROSS_TEAM_APPROVED requestId={} userId={} targetProfileId={} approverId={}",
                requestId, request.getUserId(), request.getTargetProfileId(), approverId);
    }

    @Override
    @Transactional
    public void rejectCrossTeamAccess(String approverId, String requestId) {
        ProfileAccessRequest request = loadAuthorizedRequest(approverId, requestId);

        if (request.getStatus() != AccessRequestStatus.PENDING) {
            throw new AppException(ErrorCode.CROSS_TEAM_REQUEST_ALREADY_PROCESSED);
        }

        request.setStatus(AccessRequestStatus.REJECTED);
        request.setApprovedById(approverId);
        profileAccessRequestRepository.save(request);

        AUDIT_LOG.info("event=CROSS_TEAM_REJECTED requestId={} userId={} targetProfileId={} approverId={}",
                requestId, request.getUserId(), request.getTargetProfileId(), approverId);
    }

    @Override
    @Transactional
    public void removeCrossTeamAccess(String callerId, String profileId, String targetUserId) {
        // Guard: caller OWNER/ADMIN của chính profileId đang thu hồi quyền. Giữ verifyAccess ở đây
        // để outsider vẫn nhận đúng 1 lỗi generic như mọi endpoint khác (G6 IDOR test).
        profileAccessService.verifyAccess(callerId, profileId, ProfileRole.ADMIN);

        // Agency invites (V109): held to commit, before their folder rows are read — an assignment adding them to a folder
        // (FolderAssigneeServiceImpl) either finished first, so its row is deleted below, or finds them gone.
        profileAccessRepository.acquireMemberLock(ProfileMemberGuard.memberLockKey(profileId, targetUserId));

        ProfileAccess callerAccess = profileAccessRepository.findByUserIdAndProfileId(callerId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_ACCESS_DENIED));
        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(targetUserId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_MEMBER_NOT_FOUND));

        // F03-2: 2 guard còn thiếu ở cấp Profile — ADMIN không tước được quyền của OWNER, và không
        // ai xoá được OWNER cuối cùng (Profile còn 0 OWNER là trạng thái không phục hồi được qua API).
        profileMemberGuard.ensureCanActOn(callerAccess, access);
        profileMemberGuard.ensureNotLastOwner(access);

        // Audit 2026-09-12: thu hồi phải kéo theo mọi WorkspaceMember của user trong profile này — guard workspace
        // chỉ đọc WorkspaceMember, nên bản cũ (chỉ xoá ProfileAccess) để người bị thu hồi vẫn vào mọi workspace, không
        // thời hạn. Người đó đang là OWNER duy nhất của một workspace ⇒ chặn cả lượt (1116) thay vì để lại workspace
        // 0 OWNER — trạng thái chỉ sửa tay được trong DB; phải chuyển quyền sở hữu trước.
        List<WorkspaceMember> memberships = workspaceMemberRepository.findByUserIdInProfile(targetUserId, profileId);
        memberships.forEach(workspaceMemberGuard::ensureNotLastOwner);
        workspaceMemberRepository.deleteAll(memberships);

        // AF D5 (OPEN_ITEMS N48 (1)): cùng transaction dọn luôn lời mời (mọi status, mọi workspace của profile) và request của người
        // bị gỡ — hệ cũ removeFromProfileAction xoá đúng hai thứ này. Để lại hàng lời mời ACCEPTED thì mời lại rồi accept va unique V1.
        int invitationsRemoved = workspaceInvitationRepository.deleteByInvitedUserIdInProfile(targetUserId, profileId)
                + profileInvitationRepository.deleteByInvitedUserIdAndProfileId(targetUserId, profileId);
        int requestsRemoved = profileAccessRequestRepository.deleteByUserIdAndTargetProfileId(targetUserId, profileId);

        // D-AF-16: xoá CÓ ĐIỀU KIỆN role vừa đọc, không delete(access) theo id. Guard ở trên đọc role trước khi có khoá hàng — một
        // lượt chuyển quyền sở hữu commit chen giữa (người này vừa thành OWNER) thì lệnh xoá theo id vẫn chạy và profile còn 0 OWNER.
        if (profileAccessRepository.casDelete(targetUserId, profileId, access.getRole()) != 1) {
            throw new AppException(ErrorCode.PROFILE_MEMBERSHIP_CONFLICT);
        }

        AUDIT_LOG.info("event=CROSS_TEAM_REMOVED userId={} profileId={} workspaceMembershipsRemoved={} invitationsRemoved={} " +
                        "accessRequestsRemoved={} by callerId={}",
                targetUserId, profileId, memberships.size(), invitationsRemoved, requestsRemoved, callerId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProfileAccessRequestResponse> getPendingCrossTeamRequests(String callerId, String profileId) {
        profileAccessService.verifyAccess(callerId, profileId, ProfileRole.ADMIN);

        List<ProfileAccessRequest> pending =
                profileAccessRequestRepository.findByTargetProfileIdAndStatus(profileId, AccessRequestStatus.PENDING);
        if (pending.isEmpty()) {
            return List.of();
        }

        // Same batch lookup as ProfileServiceImpl.getProfileMembers — the approver needs to see who is asking.
        List<String> requesterIds = pending.stream().map(ProfileAccessRequest::getUserId).toList();
        Map<String, User> usersById = userRepository.findAllById(requesterIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        return pending.stream()
                .map(request -> {
                    User user = usersById.get(request.getUserId());
                    return ProfileAccessRequestResponse.fromEntity(
                            request,
                            user == null ? null : user.getUsername(),
                            user == null ? null : user.getDisplayName(),
                            user == null ? null : user.getAvatarUrl());
                })
                .toList();
    }

    private void ensureCallerIsSeniorSomewhere(String callerId) {
        boolean eligible = profileAccessRepository.findByUserId(callerId).stream()
                .anyMatch(pa -> pa.getRole() == ProfileRole.OWNER || pa.getRole() == ProfileRole.ADMIN);
        if (!eligible) {
            throw new AppException(ErrorCode.CROSS_TEAM_ACCESS_DENIED);
        }
    }

    // E2/E3: requestId không tồn tại VÀ requestId tồn tại nhưng approver không phải OWNER/ADMIN của
    // targetProfileId đều ném cùng 1 lỗi generic — chặn dò UUID requestId (G6).
    private ProfileAccessRequest loadAuthorizedRequest(String approverId, String requestId) {
        ProfileAccessRequest request = profileAccessRequestRepository.findById(requestId)
                .orElseThrow(() -> new AppException(ErrorCode.CROSS_TEAM_ACCESS_DENIED));

        ProfileAccess approverAccess = profileAccessRepository.findByUserIdAndProfileId(approverId, request.getTargetProfileId())
                .orElseThrow(() -> new AppException(ErrorCode.CROSS_TEAM_ACCESS_DENIED));
        if (!approverAccess.getRole().isAtLeast(ProfileRole.ADMIN)) {
            throw new AppException(ErrorCode.CROSS_TEAM_ACCESS_DENIED);
        }

        return request;
    }

    private void upsertProfileAccess(String userId, String profileId) {
        // Nếu đã có ProfileAccess từ trước (hiếm — vd approve lại sau khi từng bị revoke qua E4 rồi
        // được cấp lại qua đường khác), giữ nguyên role hiện có, không hạ cấp.
        if (profileAccessRepository.findByUserIdAndProfileId(userId, profileId).isPresent()) {
            return;
        }
        // F17 E: cấp ProfileAccess chéo team = tiêu một ghế của profile ĐÍCH.
        profileQuotaPort.assertCanAddSeat(profileId);
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(userId)
                .profileId(profileId)
                .role(ProfileRole.USER)
                .build());
    }
}
