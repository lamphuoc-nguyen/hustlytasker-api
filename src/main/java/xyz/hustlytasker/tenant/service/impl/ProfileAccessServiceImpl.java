package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.ProfileStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;

@Service
@RequiredArgsConstructor
public class ProfileAccessServiceImpl implements ProfileAccessService {

    private final ProfileAccessRepository profileAccessRepository;
    private final ProfileRepository profileRepository;

    @Override
    public void verifyAccess(String userId, String profileId, ProfileRole minRole) {
        verifyAccessAllowingTrashed(userId, profileId, minRole);

        // P6 C8 — THỨ TỰ là hợp đồng, không phải tình cờ: quyền trước, status sau. Đảo lại sẽ để
        // PROFILE_SOFT_DELETED (1227) lộ ra cho BẤT KỲ ai đoán đúng một profileId, kể cả người chưa
        // từng có ProfileAccess — đúng oracle IDOR mà mã generic 1102 sinh ra để chặn. Cùng lý lẽ
        // ClientServiceImpl.getClients đã viết cho cặp verifyAccess/loadActiveWorkspace.
        if (!profileRepository.existsByIdAndStatus(profileId, ProfileStatus.ACTIVE)) {
            throw new AppException(ErrorCode.PROFILE_SOFT_DELETED);
        }
    }

    @Override
    public void verifyAccessAllowingTrashed(String userId, String profileId, ProfileRole minRole) {
        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_ACCESS_DENIED));

        if (!access.getRole().isAtLeast(minRole)) {
            throw new AppException(ErrorCode.PROFILE_ACCESS_DENIED);
        }
    }
}
