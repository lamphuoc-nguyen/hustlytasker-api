package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.dto.request.CreateProfileRequest;
import xyz.hustlytasker.tenant.dto.request.CreateWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.response.ProfileMemberResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileResponse;
import xyz.hustlytasker.tenant.dto.response.SelectProfileResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceResponse;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.ProfileService;
import xyz.hustlytasker.tenant.util.WorkspaceCycleParser;
import xyz.hustlytasker.tenant.util.WorkspaceLimitGuard;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ProfileServiceImpl implements ProfileService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");

    private final ProfileRepository profileRepository;
    private final ProfileAccessRepository profileAccessRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final JwtUtil jwtUtil;
    private final RateLimitService rateLimitService;
    private final ProfileAccessService profileAccessService;
    private final UserRepository userRepository;
    private final WorkspaceLimitGuard workspaceLimitGuard;

    @Override
    @Transactional
    public ProfileResponse createProfile(String userId, CreateProfileRequest request) {
        // G1: chống spam tạo Profile hàng loạt, key theo userId.
        if (!rateLimitService.isProfileCreateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        Profile profile = profileRepository.save(Profile.builder()
                .name(request.getName())
                .build());

        profileAccessRepository.save(ProfileAccess.builder()
                .userId(userId)
                .profileId(profile.getId())
                .role(ProfileRole.OWNER)
                .build());

        log.info("Profile created: id={}, ownerId={}", profile.getId(), userId);
        AUDIT_LOG.info("event=PROFILE_CREATE userId={} profileId={}", userId, profile.getId());
        return ProfileResponse.fromEntity(profile, ProfileRole.OWNER);
    }

    @Override
    public List<ProfileResponse> getMyProfiles(String userId) {
        List<ProfileAccess> accesses = profileAccessRepository.findByUserId(userId);
        if (accesses.isEmpty()) {
            return List.of();
        }

        java.util.Map<String, ProfileRole> roleByProfileId = accesses.stream()
                .collect(java.util.stream.Collectors.toMap(ProfileAccess::getProfileId, ProfileAccess::getRole));

        List<String> profileIds = List.copyOf(roleByProfileId.keySet());
        return profileRepository.findAllById(profileIds).stream()
                .map(profile -> ProfileResponse.fromEntity(profile, roleByProfileId.get(profile.getId())))
                .toList();
    }

    @Override
    public List<WorkspaceResponse> getProfileWorkspaces(String userId, String profileId) {
        // Không phân biệt "profile không tồn tại" và "không có quyền" — tránh chặn dò UUID (B4).
        boolean hasAccess = profileAccessRepository.existsByUserIdAndProfileId(userId, profileId);
        if (!hasAccess) {
            throw new AppException(ErrorCode.PROFILE_NOT_FOUND);
        }

        return workspaceRepository.findByProfileIdAndStatus(profileId, WorkspaceStatus.ACTIVE).stream()
                .map(WorkspaceResponse::fromEntity)
                .toList();
    }

    @Override
    public SelectProfileResponse selectProfile(String userId, String role, Integer sessionVersion, String profileId) {
        // 403 generic — không phân biệt "profileId không tồn tại" và "không có ProfileAccess" (C2).
        boolean hasAccess = profileAccessRepository.existsByUserIdAndProfileId(userId, profileId);
        if (!hasAccess) {
            throw new AppException(ErrorCode.PROFILE_ACCESS_DENIED);
        }

        // Chỉ re-sign access token ngắn hạn với claim activeProfileId mới — không đụng tới
        // session/refresh token hiện có (giữ nguyên thiết bị đang đăng nhập).
        String newAccessToken = jwtUtil.generateAccessToken(userId, role, sessionVersion, profileId);

        return SelectProfileResponse.builder()
                .accessToken(newAccessToken)
                .activeProfileId(profileId)
                .build();
    }

    @Override
    @Transactional
    public WorkspaceResponse createWorkspace(String userId, String profileId, CreateWorkspaceRequest request) {
        // D1: chỉ OWNER/ADMIN của Profile mới được tạo Workspace mới trong Profile đó (D6: dùng chung 1 chỗ verify).
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.ADMIN);

        // G1: chống spam tạo Workspace hàng loạt, key theo userId.
        if (!rateLimitService.isWorkspaceCreateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        // F02-3: trần 10 Workspace ACTIVE/Profile trước đây chỉ enforce ở rollover (E1), nên chạm
        // trần rồi chỉ cần chuyển sang endpoint này là tạo tiếp được. Rate limit ở trên giới hạn
        // TỐC ĐỘ, không giới hạn TỔNG SỐ — hai thứ khác nhau.
        workspaceLimitGuard.ensureCanOwnAnother(userId, profileId);

        // E2 fix: best-effort ghi cycleMonth/cycleYear ngay lúc tạo nếu tên khớp "Tháng M/YYYY",
        // để rollover sau này không phải parse lại tên hiển thị (nguồn sự thật là cột có cấu trúc).
        var cycle = WorkspaceCycleParser.parse(request.getName()).orElse(null);

        Workspace workspace;
        try {
            // saveAndFlush (không phải save): buộc INSERT thực thi ngay để bắt được vi phạm unique index
            // đồng bộ ở đây — save() một mình có thể hoãn INSERT tới lúc transaction commit.
            workspace = workspaceRepository.saveAndFlush(Workspace.builder()
                    .name(request.getName())
                    .description(request.getDescription())
                    .profileId(profileId)
                    .cycleMonth(cycle == null ? null : cycle.month())
                    .cycleYear(cycle == null ? null : cycle.year())
                    .build());
        } catch (DataIntegrityViolationException e) {
            // #4 fix: partial unique index (profileId, name) WHERE status=ACTIVE (V4) là backstop DB-level
            // cho race condition double-submit — check tên trùng ở tầng app không atomic với insert.
            throw new AppException(ErrorCode.WORKSPACE_ALREADY_EXISTS);
        }

        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(userId)
                .workspaceId(workspace.getId())
                .role(WorkspaceRole.OWNER)
                .build());

        log.info("Workspace created: id={}, profileId={}, creatorId={}", workspace.getId(), profileId, userId);
        AUDIT_LOG.info("event=WORKSPACE_CREATE userId={} profileId={} workspaceId={}", userId, profileId, workspace.getId());
        return WorkspaceResponse.fromEntity(workspace);
    }

    @Override
    public List<WorkspaceResponse> getWorkspaceTrash(String userId, String profileId) {
        // D5: chỉ OWNER của Profile thấy được trash.
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.OWNER);

        return workspaceRepository.findByProfileIdAndStatus(profileId, WorkspaceStatus.SOFT_DELETED).stream()
                .map(WorkspaceResponse::fromEntity)
                .toList();
    }

    @Override
    public List<ProfileMemberResponse> getProfileMembers(String userId, String profileId) {
        // Bất kỳ role nào (kể cả CLIENT, ordinal thấp nhất) đều xem được roster — chỉ cần có ProfileAccess.
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.CLIENT);

        List<ProfileAccess> accesses = profileAccessRepository.findByProfileId(profileId);
        if (accesses.isEmpty()) {
            return List.of();
        }

        List<String> memberIds = accesses.stream().map(ProfileAccess::getUserId).toList();
        Map<String, User> usersById = userRepository.findAllById(memberIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        return accesses.stream()
                .map(access -> {
                    User user = usersById.get(access.getUserId());
                    return ProfileMemberResponse.fromEntity(
                            access,
                            user == null ? null : user.getUsername(),
                            user == null ? null : user.getDisplayName(),
                            user == null ? null : user.getAvatarUrl());
                })
                .toList();
    }
}
