package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.tenant.entity.ProfileStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.user.lookup.UserLookupGuardPort;

/** OC B2 — {@code tenant} trả lời hai câu của {@link UserLookupGuardPort}; xem javadoc port về vì sao nằm ở đây. */
@Component
@RequiredArgsConstructor
public class UserLookupGuardAdapter implements UserLookupGuardPort {

    private final ProfileAccessRepository profileAccessRepository;
    private final RateLimitService rateLimitService;

    @Override
    public boolean isLookupAllowed(String callerUserId) {
        return rateLimitService.isUserLookupAllowed(callerUserId);
    }

    @Override
    public boolean sharesAnActiveProfile(String callerUserId, String targetUserId) {
        return profileAccessRepository.existsSharedProfileInStatus(callerUserId, targetUserId, ProfileStatus.ACTIVE);
    }
}
