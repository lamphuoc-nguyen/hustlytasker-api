package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.contact.ContactShareAccess;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.entity.ShareLinkUnlock;
import xyz.hustlytasker.review.repository.GuestSessionRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.repository.ShareLinkUnlockRepository;
import xyz.hustlytasker.review.service.GuestSessionService;
import xyz.hustlytasker.review.service.GuestShareGateService;
import xyz.hustlytasker.review.util.GuestTokenGenerator;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * W5-C — see {@link ContactShareAccess}. The share is found the way the send chain made it (the task's newest
 * non-revoked {@code CLIENT_BOARD}), and then asked the gate's own question ({@link GuestShareGateService#requireShare}),
 * so a personal link can never open something the {@code /r/} page itself would refuse.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContactShareAccessImpl implements ContactShareAccess {

    private final ShareLinkRepository shareLinkRepository;
    private final ShareLinkUnlockRepository shareLinkUnlockRepository;
    private final GuestSessionRepository guestSessionRepository;
    private final GuestShareGateService guestShareGateService;
    private final GuestSessionService guestSessionService;
    private final ReviewProperties reviewProperties;
    private final Clock clock;

    @Override
    @Transactional
    public Optional<ContactLanding> openForContact(String workspaceId, String taskId, String name, String email,
                                                   String userAgent) {
        if (workspaceId == null || taskId == null || name == null || name.isBlank()) {
            return Optional.empty();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        ShareLink share = shareLinkRepository
                .findByWorkspaceIdAndTaskIdAndNameAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(workspaceId, taskId,
                        SharesServiceImpl.PRIMARY_SHARE_NAME)
                .stream()
                .filter(s -> s.getExpiresAt() == null || s.getExpiresAt().isAfter(now))
                .findFirst()
                .orElse(null);
        if (share == null) {
            return Optional.empty();
        }
        // The gate's own checks, in its own order (revoked / workspace trashed -> expired -> brand password missing ->
        // password needed). "Password needed" is the one we answer ourselves, below; any other refusal = nothing to show.
        try {
            guestShareGateService.requireShare(share.getSlug(), null);
        } catch (AppException e) {
            if (e.getErrorCode() != ErrorCode.SHARE_PASSWORD_REQUIRED) {
                return Optional.empty();
            }
        }
        String unlockToken = null;
        String unlockId = null;
        if (share.getPasswordHash() != null) {
            unlockToken = GuestTokenGenerator.generate();
            unlockId = shareLinkUnlockRepository.saveAndFlush(ShareLinkUnlock.builder()
                    .shareLinkId(share.getId())
                    .tokenHash(GuestTokenGenerator.hash(unlockToken))
                    .expiresAt(now.plusHours(reviewProperties.getShare().getUnlockTtlHours()))
                    .createdAt(now)
                    .build()).getId();
        }
        String normalizedEmail = email == null || email.isBlank() ? "" : email.trim().toLowerCase(java.util.Locale.ROOT);
        GuestSessionService.IdentityResult identity = guestSessionService.createGuestSession(share.getId(), name.trim(),
                normalizedEmail, userAgent);
        GuestSession session = identity.guestSession();
        if (!normalizedEmail.isEmpty()) {
            // The agency typed this address into its own contact directory: as good as a verified PIN.
            session.setEmailVerifiedAt(now);
            session = guestSessionRepository.saveAndFlush(session);
        }
        return Optional.of(new ContactLanding(share.getSlug(), identity.rawToken(), unlockToken, session.getId(),
                session.getName(), normalizedEmail.isEmpty() ? null : normalizedEmail, unlockId));
    }

    @Override
    @Transactional
    public void endAccess(Collection<String> guestSessionIds, Collection<String> shareLinkUnlockIds) {
        LocalDateTime now = LocalDateTime.now(clock);
        List<String> sessionIds = ids(guestSessionIds);
        if (!sessionIds.isEmpty()) {
            List<GuestSession> live = guestSessionRepository.findAllById(sessionIds).stream()
                    .filter(s -> s.getExpiresAt().isAfter(now))
                    .toList();
            // Expired, not deleted: the rows author comments and decisions (V9). Same reading as a session that timed out.
            live.forEach(s -> s.setExpiresAt(now));
            guestSessionRepository.saveAll(live);
        }
        List<String> unlockIds = ids(shareLinkUnlockIds);
        if (!unlockIds.isEmpty()) {
            // Same: expired, so the gate refuses the token at once; the janitor deletes the row later.
            List<ShareLinkUnlock> live = shareLinkUnlockRepository.findAllById(unlockIds).stream()
                    .filter(u -> u.getExpiresAt().isAfter(now))
                    .toList();
            live.forEach(u -> u.setExpiresAt(now));
            shareLinkUnlockRepository.saveAll(live);
        }
    }

    private static List<String> ids(Collection<String> ids) {
        return ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
    }
}
