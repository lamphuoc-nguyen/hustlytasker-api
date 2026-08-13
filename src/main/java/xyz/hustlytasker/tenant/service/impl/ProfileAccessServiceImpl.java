package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;

@Service
@RequiredArgsConstructor
public class ProfileAccessServiceImpl implements ProfileAccessService {

    private final ProfileAccessRepository profileAccessRepository;

    @Override
    public void verifyAccess(String userId, String profileId, ProfileRole minRole) {
        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_ACCESS_DENIED));

        // ProfileRole khai báo theo thứ tự OWNER, ADMIN, USER, CLIENT -> ordinal nhỏ hơn nghĩa là quyền cao hơn.
        if (access.getRole().ordinal() > minRole.ordinal()) {
            throw new AppException(ErrorCode.PROFILE_ACCESS_DENIED);
        }
    }
}
