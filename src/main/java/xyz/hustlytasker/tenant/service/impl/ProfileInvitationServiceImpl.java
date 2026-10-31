package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.tenant.dto.request.InviteToAgencyRequest;
import xyz.hustlytasker.tenant.dto.response.AcceptInvitationResponse;
import xyz.hustlytasker.tenant.dto.response.InviteToAgencyResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceInvitationResponse;
import xyz.hustlytasker.tenant.entity.InvitationScope;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileInvitation;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.ProfileStatus;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileInvitationRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.ProfileInvitationService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The agency twin of {@link WorkspaceInvitationServiceImpl}. Deliberately parallel to it step by step: where a step differs, the
 * comment says why; where it does not, the reason is the one written there (normalised lookup, CAS on the answer, expiry written
 * in its own transaction, seat spent on accept, write first and mail after).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProfileInvitationServiceImpl implements ProfileInvitationService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");
    private static final int INVITATION_EXPIRY_DAYS = 14;

    private final ProfileInvitationRepository profileInvitationRepository;
    private final ProfileAccessRepository profileAccessRepository;
    private final ProfileRepository profileRepository;
    private final UserRepository userRepository;
    private final NotificationRepository notificationRepository;
    private final ProfileAccessService profileAccessService;
    private final RateLimitService rateLimitService;
    private final ProfileQuotaPort profileQuotaPort;
    private final AuditPort tenantAuditPort;
    private final EmailService emailService;
    private final NotificationEmailGate notificationEmailGate;
    private final InvitationLazyExpiryWriter invitationLazyExpiryWriter;
    private final Clock clock;

    @Override
    @Transactional
    public InviteToAgencyResponse invite(String callerId, String profileId, InviteToAgencyRequest request) {
        // verifyAccess also refuses a trashed agency and a LOCKED plan.
        profileAccessService.verifyAccess(callerId, profileId, ProfileInvitation.MIN_INVITER_ROLE);
        profileQuotaPort.assertWriteAllowed(profileId);
        if (!rateLimitService.isInviteCallerAllowed(callerId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        User target = userRepository.findByEmailOrUsername(request.getUsernameOrEmail().trim().toLowerCase())
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // The limiter's pair key takes any scope id; a profile id cannot collide with a workspace id (both UUIDs).
        if (!rateLimitService.isInviteTargetAllowed(profileId, target.getId())) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        Optional<ProfileAccess> access = profileAccessRepository.findByUserIdAndProfileId(target.getId(), profileId);
        if (access.isPresent()) {
            // Unlike a folder invite there is nothing to add someone to directly: they are in the agency already.
            throw new AppException(access.get().getRole() == ProfileRole.CLIENT
                    ? ErrorCode.INVITATION_TARGET_IS_CLIENT
                    : ErrorCode.PROFILE_ALREADY_MEMBER);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        Optional<ProfileInvitation> open = profileInvitationRepository
                .findByProfileIdAndInvitedUserIdAndStatus(profileId, target.getId(), InvitationStatus.PENDING);
        boolean reinvite = open.isPresent() && open.get().getExpiresAt().isAfter(now);
        ProfileInvitation invitation;
        try {
            if (reinvite) {
                invitation = open.get();
                invitation.setMessage(request.getMessage());
                invitation.setExpiresAt(now.plusDays(INVITATION_EXPIRY_DAYS));
                invitation = profileInvitationRepository.saveAndFlush(invitation);
            } else {
                // saveAndFlush before the INSERT: the partial unique index counts this row until EXPIRED is really written.
                open.ifPresent(stale -> {
                    stale.setStatus(InvitationStatus.EXPIRED);
                    profileInvitationRepository.saveAndFlush(stale);
                });
                invitation = profileInvitationRepository.saveAndFlush(ProfileInvitation.builder()
                        .profileId(profileId)
                        .invitedUserId(target.getId())
                        .invitedById(callerId)
                        .message(request.getMessage())
                        .status(InvitationStatus.PENDING)
                        .expiresAt(now.plusDays(INVITATION_EXPIRY_DAYS))
                        .build());
            }
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.INVITATION_RACE_CONFLICT);
        }

        AUDIT_LOG.info("event=AGENCY_MEMBER_INVITED userId={} profileId={} invitedById={} reinvite={}",
                target.getId(), profileId, callerId, reinvite);
        audit(profileId, callerId, reinvite ? "agency.invite_resent" : "agency.invited", invitation.getId());
        notifyTarget(target, profileId, callerId, request.getMessage());

        return InviteToAgencyResponse.builder().invitationId(invitation.getId()).reinvite(reinvite).build();
    }

    private void notifyTarget(User target, String profileId, String inviterId, String message) {
        String agencyName = agencyName(profileId);
        String inviterUsername = userRepository.findById(inviterId).map(User::getUsername).orElse(inviterId);
        Notification saved = notificationRepository.saveAndFlush(Notification.builder()
                .userId(target.getId())
                .type(NotificationType.WORKSPACE_INVITATION_RECEIVED)
                .title("Invitation to join " + agencyName)
                .body("You have been invited to join the agency " + agencyName + ". You'll see the tasks assigned to you.")
                .actorId(inviterId)
                .build());
        notificationEmailGate.maybeSend(saved, email ->
                emailService.sendAgencyInvitationEmail(email, agencyName, inviterUsername, message));
    }

    @Override
    @Transactional(readOnly = true)
    public List<WorkspaceInvitationResponse> getInvitations(String callerId, String profileId, InvitationStatus statusFilter) {
        profileAccessService.verifyAccess(callerId, profileId, ProfileInvitation.MIN_INVITER_ROLE);

        List<ProfileInvitation> invitations = statusFilter == null
                ? profileInvitationRepository.findByProfileIdOrderByCreatedAtDesc(profileId)
                : profileInvitationRepository.findByProfileIdAndStatusOrderByCreatedAtDesc(profileId, statusFilter);
        Map<String, User> invitees = usersById(invitations.stream().map(ProfileInvitation::getInvitedUserId).toList());
        return invitations.stream()
                .map(invitation -> WorkspaceInvitationResponse.fromEntity(invitation, invitees.get(invitation.getInvitedUserId())))
                .toList();
    }

    @Override
    @Transactional
    public void revoke(String callerId, String profileId, String invitationId) {
        profileAccessService.verifyAccessIgnoringLock(callerId, profileId, ProfileInvitation.MIN_INVITER_ROLE);

        ProfileInvitation invitation = profileInvitationRepository.findByIdAndProfileId(invitationId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.INVITATION_NOT_FOUND));
        // Through the CAS, not save(): an accept racing this revoke must not be overwritten after it has given the access.
        if (invitation.getStatus() != InvitationStatus.PENDING || profileInvitationRepository.casUpdateStatus(
                invitationId, InvitationStatus.PENDING, InvitationStatus.REVOKED, LocalDateTime.now(clock)) == 0) {
            return;
        }

        AUDIT_LOG.info("event=AGENCY_INVITATION_REVOKED invitationId={} profileId={} by userId={}", invitationId, profileId, callerId);
        audit(profileId, callerId, "agency.invite_revoked", invitationId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isAddressedTo(String callerId, String invitationId) {
        return profileInvitationRepository.findByIdAndInvitedUserId(invitationId, callerId).isPresent();
    }

    @Override
    @Transactional
    public AcceptInvitationResponse accept(String callerId, String invitationId) {
        ProfileInvitation invitation = loadOpen(callerId, invitationId);
        LocalDateTime now = LocalDateTime.now(clock);
        if (profileInvitationRepository.casUpdateStatus(invitationId, InvitationStatus.PENDING, InvitationStatus.ACCEPTED, now) == 0) {
            throw new AppException(ErrorCode.INVITATION_RACE_CONFLICT);
        }

        // Every refusal below rolls the CAS back, so the invitation stays open to answer again.
        String profileId = invitation.getProfileId();
        Profile profile = profileRepository.findById(profileId)
                .filter(p -> p.getStatus() == ProfileStatus.ACTIVE)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_SOFT_DELETED));
        profileQuotaPort.assertWriteAllowed(profileId);

        Optional<ProfileAccess> access = profileAccessRepository.findByUserIdAndProfileId(callerId, profileId);
        if (access.filter(a -> a.getRole() == ProfileRole.CLIENT).isPresent()) {
            throw new AppException(ErrorCode.INVITATION_TARGET_IS_CLIENT);
        }
        // Someone who got in meanwhile (a folder invite) keeps their role and spends no second seat.
        if (access.isEmpty()) {
            profileQuotaPort.assertCanAddSeat(profileId);
            profileAccessRepository.save(ProfileAccess.builder()
                    .userId(callerId)
                    .profileId(profileId)
                    .role(ProfileRole.USER)
                    .build());
        }

        AUDIT_LOG.info("event=AGENCY_MEMBER_JOINED userId={} profileId={} invitationId={}", callerId, profileId, invitationId);
        audit(profileId, callerId, "agency.joined", invitationId);
        notifyInviterOfResponse(invitation, profile.getName(), callerId, true);

        return AcceptInvitationResponse.builder()
                .scope(InvitationScope.AGENCY)
                .profileId(profileId)
                .profileName(profile.getName())
                .build();
    }

    @Override
    @Transactional
    public void decline(String callerId, String invitationId) {
        ProfileInvitation invitation = loadOpen(callerId, invitationId);
        if (profileInvitationRepository.casUpdateStatus(invitationId, InvitationStatus.PENDING, InvitationStatus.DECLINED,
                LocalDateTime.now(clock)) == 0) {
            throw new AppException(ErrorCode.INVITATION_RACE_CONFLICT);
        }

        AUDIT_LOG.info("event=AGENCY_INVITATION_DECLINED invitationId={} profileId={} userId={}",
                invitationId, invitation.getProfileId(), callerId);
        audit(invitation.getProfileId(), callerId, "agency.invite_declined", invitationId);
        notifyInviterOfResponse(invitation, agencyName(invitation.getProfileId()), callerId, false);
    }

    /** The caller's own open invitation, or the refusal the folder path gives. An expired one is marked so, in its own transaction. */
    private ProfileInvitation loadOpen(String callerId, String invitationId) {
        ProfileInvitation invitation = profileInvitationRepository.findByIdAndInvitedUserId(invitationId, callerId)
                .orElseThrow(() -> new AppException(ErrorCode.INVITATION_NOT_FOUND));
        if (invitation.getStatus() != InvitationStatus.PENDING) {
            throw new AppException(ErrorCode.INVITATION_ALREADY_PROCESSED);
        }
        if (!invitation.getExpiresAt().isAfter(LocalDateTime.now(clock))) {
            invitationLazyExpiryWriter.markAgencyInvitationExpiredIfStillPending(invitationId);
            throw new AppException(ErrorCode.INVITATION_EXPIRED);
        }
        return invitation;
    }

    @Override
    @Transactional(readOnly = true)
    public List<WorkspaceInvitationResponse> getMyPendingInvitations(String callerId) {
        List<ProfileInvitation> open = profileInvitationRepository.findByInvitedUserIdAndStatusAndExpiresAtAfter(
                callerId, InvitationStatus.PENDING, LocalDateTime.now(clock));
        if (open.isEmpty()) {
            return List.of();
        }
        // A trashed agency cannot be joined (1227), so its invitation is not offered.
        Map<String, String> liveAgencies = profileRepository.findAllById(open.stream().map(ProfileInvitation::getProfileId).distinct().toList())
                .stream()
                .filter(profile -> profile.getStatus() == ProfileStatus.ACTIVE)
                .collect(Collectors.toMap(Profile::getId, Profile::getName));
        Map<String, User> inviters = usersById(open.stream().map(ProfileInvitation::getInvitedById).toList());
        return open.stream()
                .filter(invitation -> liveAgencies.containsKey(invitation.getProfileId()))
                .map(invitation -> WorkspaceInvitationResponse.forInvitee(invitation, liveAgencies.get(invitation.getProfileId()),
                        nameOf(inviters.get(invitation.getInvitedById()))))
                .toList();
    }

    private void notifyInviterOfResponse(ProfileInvitation invitation, String agencyName, String targetId, boolean accepted) {
        User inviter = userRepository.findById(invitation.getInvitedById()).orElse(null);
        User target = userRepository.findById(targetId).orElse(null);
        if (inviter == null || target == null) {
            return;
        }
        String action = accepted ? "accepted" : "declined";
        Notification saved = notificationRepository.saveAndFlush(Notification.builder()
                .userId(inviter.getId())
                .type(accepted ? NotificationType.WORKSPACE_INVITATION_ACCEPTED : NotificationType.WORKSPACE_INVITATION_DECLINED)
                .title(target.getUsername() + " " + action + " your invitation")
                .body(target.getUsername() + " " + action + " the invitation to join the agency " + agencyName + ".")
                .actorId(targetId)
                .build());
        notificationEmailGate.maybeSend(saved, email ->
                emailService.sendAgencyInvitationRespondedEmail(email, agencyName, target.getUsername(), accepted));
    }

    private String agencyName(String profileId) {
        return profileRepository.findById(profileId).map(Profile::getName).orElse("");
    }

    private Map<String, User> usersById(List<String> userIds) {
        List<String> ids = userIds.stream().filter(Objects::nonNull).distinct().toList();
        return ids.isEmpty() ? Map.of()
                : userRepository.findAllById(ids).stream().collect(Collectors.toMap(User::getId, Function.identity()));
    }

    private static String nameOf(User user) {
        if (user == null) {
            return null;
        }
        return user.getDisplayName() != null && !user.getDisplayName().isBlank() ? user.getDisplayName() : user.getUsername();
    }

    /** One team-level Activity row. Best-effort like the folder path: an audit write must never undo the membership change. */
    private void audit(String profileId, String actorUserId, String action, String invitationId) {
        try {
            tenantAuditPort.record(null, profileId, actorUserId, action, "ProfileInvitation", invitationId);
        } catch (RuntimeException e) {
            log.warn("agency.audit_write_failed action={} profileId={} invitationId={}", action, profileId, invitationId, e);
        }
    }
}
