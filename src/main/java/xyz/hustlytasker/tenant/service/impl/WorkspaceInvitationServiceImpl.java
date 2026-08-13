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
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.dto.request.InviteToWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.response.AcceptInvitationResponse;
import xyz.hustlytasker.tenant.dto.response.InviteToWorkspaceResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceInvitationResponse;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceInvitation;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.notification.entity.Notification;
import xyz.hustlytasker.tenant.notification.entity.NotificationType;
import xyz.hustlytasker.tenant.notification.repository.NotificationRepository;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceInvitationService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceInvitationServiceImpl implements WorkspaceInvitationService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");
    private static final int INVITATION_EXPIRY_DAYS = 14;

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceInvitationRepository workspaceInvitationRepository;
    private final ProfileAccessRepository profileAccessRepository;
    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ProfileAccessService profileAccessService;
    private final RateLimitService rateLimitService;
    private final EmailService emailService;
    private final InvitationLazyExpiryWriter invitationLazyExpiryWriter;

    @Override
    @Transactional
    public InviteToWorkspaceResponse inviteToWorkspace(String callerId, String workspaceId, InviteToWorkspaceRequest request) {
        // Bước 1: verifyWorkspaceAccess(workspaceId, ADMIN) — tái dùng C5/F02, generic WORKSPACE_ACCESS_DENIED.
        workspaceAccessService.verifyAccess(callerId, workspaceId, WorkspaceRole.ADMIN);

        // Bước 2 (gap phát hiện từ code thật — verifyAccess không load Workspace, không tự chặn workspace đã trash):
        // load Workspace 1 lần, dùng chung cho bước 2 và bước 3. status khác ACTIVE -> lỗi rõ ràng,
        // không phải generic IDOR-style (caller đã có quyền truy cập workspace tồn tại thật).
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }

        // Bước 3 (chuyển từ B1 — B2 là endpoint public độc lập, guard phải nằm ở service layer để
        // không bị bypass khi gọi thẳng B2, không chỉ qua B1): chỉ OWNER của Profile được cấp role ADMIN.
        if (request.getRole() == WorkspaceRole.ADMIN) {
            profileAccessService.verifyAccess(callerId, workspace.getProfileId(), ProfileRole.OWNER);
        }

        // Bước 4: rate limit caller — 40 lời mời/giờ, không giới hạn theo 1 workspace cụ thể.
        if (!rateLimitService.isInviteCallerAllowed(callerId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        // Bước 5: tìm target theo email/username — không tồn tại thì lộ lỗi rõ ràng (chấp nhận có
        // chủ đích, xem B2 bước 5 trong F03_MEMBERSHIP_INVITE_CHECKLIST.md).
        User target = userRepository.findByEmailOrUsername(request.getUsernameOrEmail())
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // Bước 6: rate limit cặp (workspace, target) — 5 lời mời/24h, chống spam 1 người bị mời liên tục.
        if (!rateLimitService.isInviteTargetAllowed(workspaceId, target.getId())) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        // Bước 7: đã là member -> idempotent, lỗi rõ ràng.
        if (workspaceMemberRepository.existsByUserIdAndWorkspaceId(target.getId(), workspaceId)) {
            throw new AppException(ErrorCode.WORKSPACE_ALREADY_MEMBER);
        }

        boolean isSameProfile = profileAccessRepository.existsByUserIdAndProfileId(target.getId(), workspace.getProfileId());

        InviteToWorkspaceResponse response;
        if (isSameProfile) {
            // Bước 8: direct add — không qua PENDING.
            response = directAdd(callerId, workspace, target, request.getRole());
        } else {
            // Bước 9: tạo mới hoặc re-invite nếu đã có PENDING cùng cặp.
            response = createOrReinvite(callerId, workspace, target, request);
        }

        return response;
    }

    private InviteToWorkspaceResponse directAdd(String callerId, Workspace workspace, User target, WorkspaceRole role) {
        WorkspaceMember member = workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(target.getId())
                .workspaceId(workspace.getId())
                .role(role)
                .build());

        // Bước 10: MEMBER_JOINED (không phải MEMBER_INVITED) vì không đi qua trạng thái PENDING.
        AUDIT_LOG.info("event=MEMBER_JOINED userId={} workspaceId={} invitedById={} role={} directAdd=true",
                target.getId(), workspace.getId(), callerId, role);

        // Bước 11: email + notification row (B0) — cùng profile nên không có "lời mời" thật, nhưng vẫn
        // báo cho target biết họ vừa được thêm vào workspace.
        notifyTarget(target, workspace, callerId,
                "Bạn đã được thêm vào " + workspace.getName(),
                "Bạn đã được thêm trực tiếp vào workspace " + workspace.getName() + ".");

        return InviteToWorkspaceResponse.builder()
                .directAdd(true)
                .reinvite(false)
                .memberId(member.getId())
                .build();
    }

    private InviteToWorkspaceResponse createOrReinvite(String callerId, Workspace workspace, User target, InviteToWorkspaceRequest request) {
        Optional<WorkspaceInvitation> existingOpt = workspaceInvitationRepository
                .findByWorkspaceIdAndInvitedUserIdAndStatus(workspace.getId(), target.getId(), InvitationStatus.PENDING);

        LocalDateTime now = LocalDateTime.now();
        boolean reinvite;
        WorkspaceInvitation invitation;
        try {
            if (existingOpt.isPresent() && existingOpt.get().getExpiresAt().isAfter(now)) {
                // Re-invite thật: refresh expiresAt +14 ngày, cập nhật role, giữ nguyên status=PENDING.
                invitation = existingOpt.get();
                invitation.setRole(request.getRole());
                invitation.setMessage(request.getMessage());
                invitation.setExpiresAt(now.plusDays(INVITATION_EXPIRY_DAYS));
                invitation = workspaceInvitationRepository.saveAndFlush(invitation);
                reinvite = true;
            } else {
                // F0 lazy-check: nếu có 1 dòng PENDING cũ nhưng đã hết hạn, lazy-write EXPIRED trước khi
                // tạo dòng mới — nếu không, unique constraint (workspaceId, invitedUserId, status) sẽ
                // đụng nhau vì cả 2 dòng đều có status=PENDING tại thời điểm insert.
                // Bug thật bắt được lúc chạy test Giai đoạn F (không phải compile): dùng save() thường ở
                // đây (thay vì saveAndFlush()) khiến UPDATE này chỉ được stage trong persistence context,
                // chưa thật sự chạy. saveAndFlush() ở INSERT bên dưới flush TOÀN BỘ context — nhưng
                // Hibernate mặc định thực thi mọi EntityInsertAction trước EntityUpdateAction trong cùng 1
                // flush (bất kể thứ tự gọi trong code), nên INSERT dòng PENDING mới chạy trước UPDATE dòng
                // cũ về EXPIRED, va unique constraint (workspaceId, invitedUserId, status) ngay tại INSERT.
                // saveAndFlush() ở đây buộc UPDATE chạy ngay, xong hẳn trước khi INSERT dòng mới.
                existingOpt.ifPresent(stale -> {
                    stale.setStatus(InvitationStatus.EXPIRED);
                    workspaceInvitationRepository.saveAndFlush(stale);
                });

                invitation = workspaceInvitationRepository.saveAndFlush(WorkspaceInvitation.builder()
                        .workspaceId(workspace.getId())
                        .invitedUserId(target.getId())
                        .invitedById(callerId)
                        .role(request.getRole())
                        .message(request.getMessage())
                        .token(UUID.randomUUID().toString())
                        .status(InvitationStatus.PENDING)
                        .expiresAt(now.plusDays(INVITATION_EXPIRY_DAYS))
                        .build());
                reinvite = false;
            }
        } catch (DataIntegrityViolationException e) {
            // Backstop DB-level (constraint có sẵn trong V1 baseline, xem A8) cho race giữa 2 request
            // cùng lúc đều pass qua bước check ở trên rồi cùng insert/update.
            throw new AppException(ErrorCode.INVITATION_RACE_CONFLICT);
        }

        // Bước 10: MEMBER_INVITED.
        AUDIT_LOG.info("event=MEMBER_INVITED userId={} workspaceId={} invitedById={} role={} reinvite={}",
                target.getId(), workspace.getId(), callerId, request.getRole(), reinvite);

        // Bước 11: email + notification row (B0).
        notifyTarget(target, workspace, callerId,
                "Lời mời tham gia " + workspace.getName(),
                "Bạn có 1 lời mời tham gia workspace " + workspace.getName() + ".");

        return InviteToWorkspaceResponse.builder()
                .directAdd(false)
                .reinvite(reinvite)
                .invitationId(invitation.getId())
                .build();
    }

    private void notifyTarget(User target, Workspace workspace, String inviterId, String title, String body) {
        String inviterUsername = userRepository.findById(inviterId).map(User::getUsername).orElse(inviterId);
        emailService.sendWorkspaceInvitationEmail(target.getEmail(), workspace.getName(), inviterUsername, null);

        // B0: chỉ 1 dòng ghi thẳng vào bảng Notification (chưa có bell icon/real-time — TODO(P7)).
        notificationRepository.save(Notification.builder()
                .userId(target.getId())
                .type(NotificationType.WORKSPACE_INVITATION_RECEIVED)
                .title(title)
                .body(body)
                .actorId(inviterId)
                .build());
    }

    @Override
    @Transactional
    public InviteToWorkspaceResponse inviteToWorkspaceViaProfile(String callerId, String profileId, String workspaceId, InviteToWorkspaceRequest request) {
        // Xác nhận nested route đúng ngữ nghĩa: workspaceId thực sự thuộc profileId trong path.
        // Không phải guard bảo mật (authorization thật vẫn là bước 1 của inviteToWorkspace, dựa trên
        // workspaceId) — chỉ tránh URL nesting sai lệch (profileId không khớp workspace thật).
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (!profileId.equals(workspace.getProfileId())) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }

        return inviteToWorkspace(callerId, workspaceId, request);
    }

    @Override
    @Transactional
    public void revokeInvitation(String callerId, String workspaceId, String invitationId) {
        workspaceAccessService.verifyAccess(callerId, workspaceId, WorkspaceRole.ADMIN);

        WorkspaceInvitation invitation = workspaceInvitationRepository.findById(invitationId)
                .filter(inv -> inv.getWorkspaceId().equals(workspaceId))
                .orElseThrow(() -> new AppException(ErrorCode.INVITATION_NOT_FOUND));

        // Idempotent: chỉ áp dụng khi đang PENDING, giống nguyên tắc soft-delete idempotent của F02 D3.
        if (invitation.getStatus() != InvitationStatus.PENDING) {
            return;
        }

        invitation.setStatus(InvitationStatus.REVOKED);
        invitation.setRespondedAt(LocalDateTime.now());
        workspaceInvitationRepository.save(invitation);

        AUDIT_LOG.info("event=INVITATION_REVOKED invitationId={} workspaceId={} by userId={}", invitationId, workspaceId, callerId);
    }

    @Override
    @Transactional
    public AcceptInvitationResponse acceptInvitation(String callerId, String invitationId) {
        // Bước 1 (đã xác nhận bỏ, xem F03_MEMBERSHIP_INVITE_CHECKLIST.md C1 bước 1): JwtAuthenticationFilter
        // re-query sessionVersion từ DB (qua CustomUserDetailsService) trên MỌI request, request đã bị chặn
        // 401 trước khi tới đây nếu session bị revoke — không cần fresh-check lại trong service.

        // Bước 2: probe pattern — invitation của người khác trả cùng lỗi generic với không tồn tại.
        WorkspaceInvitation invitation = workspaceInvitationRepository.findByIdAndInvitedUserId(invitationId, callerId)
                .orElseThrow(() -> new AppException(ErrorCode.INVITATION_NOT_FOUND));

        // Bước 3: status/expiry — business info hợp lệ để lộ cho chính chủ lời mời (đã xác nhận sở hữu ở bước 2).
        if (invitation.getStatus() != InvitationStatus.PENDING) {
            throw new AppException(ErrorCode.INVITATION_ALREADY_PROCESSED);
        }
        LocalDateTime now = LocalDateTime.now();
        if (!invitation.getExpiresAt().isAfter(now)) {
            // F0 lazy-write: REQUIRES_NEW (xem InvitationLazyExpiryWriter) để write này commit độc lập,
            // sống sót qua rollback của transaction hiện tại khi throw ngay bên dưới.
            invitationLazyExpiryWriter.markExpiredIfStillPending(invitationId);
            throw new AppException(ErrorCode.INVITATION_EXPIRED);
        }

        // Bước 4: CAS transaction — updateMany có điều kiện WHERE status='PENDING'; nếu rowcount=0
        // nghĩa là 1 request khác (accept/decline/revoke) đã xử lý invitation này giữa bước 3 và đây.
        int updated = workspaceInvitationRepository.casUpdateStatus(
                invitationId, InvitationStatus.PENDING, InvitationStatus.ACCEPTED, now);
        if (updated == 0) {
            throw new AppException(ErrorCode.INVITATION_RACE_CONFLICT);
        }

        // Bước 5: guard nghiệp vụ. Nếu throw ở đây, @Transactional rollback luôn CAS write ở bước 4 —
        // thứ tự khớp với sequence diagram gốc dù CAS chạy trước, vì cả 2 bước cùng 1 transaction.
        Workspace workspace = workspaceRepository.findById(invitation.getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        boolean callerIsClient = profileAccessRepository.findByUserIdAndProfileId(callerId, workspace.getProfileId())
                .map(pa -> pa.getRole() == ProfileRole.CLIENT)
                .orElse(false);
        if (callerIsClient) {
            throw new AppException(ErrorCode.INVITATION_TARGET_IS_CLIENT);
        }

        // Bước 6: workspaceMember upsert — idempotent-accept (race hoặc đã từng accept trước đó không lỗi).
        upsertWorkspaceMember(callerId, workspace.getId(), invitation.getRole());

        // Bước 7: profileAccess upsert — map WorkspaceRole -> ProfileRole theo quy tắc diagram.
        ProfileRole mappedRole = invitation.getRole() == WorkspaceRole.ADMIN ? ProfileRole.ADMIN : ProfileRole.USER;
        upsertProfileAccess(callerId, workspace.getProfileId(), mappedRole);

        // Bước 8: audit + notify inviter.
        AUDIT_LOG.info("event=MEMBER_JOINED userId={} workspaceId={} invitationId={} role={} viaAccept=true",
                callerId, workspace.getId(), invitationId, invitation.getRole());
        notifyInviterOfResponse(invitation, workspace, callerId, true);

        // Bước 9.
        return AcceptInvitationResponse.builder()
                .workspaceId(workspace.getId())
                .workspaceName(workspace.getName())
                .build();
    }

    @Override
    @Transactional
    public void declineInvitation(String callerId, String invitationId) {
        // Cùng probe pattern C1 bước 2.
        WorkspaceInvitation invitation = workspaceInvitationRepository.findByIdAndInvitedUserId(invitationId, callerId)
                .orElseThrow(() -> new AppException(ErrorCode.INVITATION_NOT_FOUND));

        if (invitation.getStatus() != InvitationStatus.PENDING) {
            throw new AppException(ErrorCode.INVITATION_ALREADY_PROCESSED);
        }
        LocalDateTime now = LocalDateTime.now();
        if (!invitation.getExpiresAt().isAfter(now)) {
            invitationLazyExpiryWriter.markExpiredIfStillPending(invitationId);
            throw new AppException(ErrorCode.INVITATION_EXPIRED);
        }

        // Không cần CAS transaction phức tạp như accept (decline không tạo side-effect nào khác
        // ngoài đổi status — xem F03_MEMBERSHIP_INVITE_CHECKLIST.md C2).
        invitation.setStatus(InvitationStatus.DECLINED);
        invitation.setRespondedAt(now);
        workspaceInvitationRepository.save(invitation);

        AUDIT_LOG.info("event=INVITATION_DECLINED invitationId={} workspaceId={} userId={}",
                invitationId, invitation.getWorkspaceId(), callerId);

        // Workspace có thể đã bị hard-delete (F02 F) trong lúc invitation vẫn PENDING — bỏ qua
        // notify (không phải lỗi nghiệp vụ, decline vẫn phải thành công) nếu không tìm thấy.
        workspaceRepository.findById(invitation.getWorkspaceId())
                .ifPresent(workspace -> notifyInviterOfResponse(invitation, workspace, callerId, false));
    }

    @Override
    public List<WorkspaceInvitationResponse> getMyPendingInvitations(String callerId) {
        // F0 lazy-check: lọc expiresAt > now ngay trong query, không chỉ dựa vào status='PENDING'.
        return workspaceInvitationRepository
                .findByInvitedUserIdAndStatusAndExpiresAtAfter(callerId, InvitationStatus.PENDING, LocalDateTime.now())
                .stream()
                .map(WorkspaceInvitationResponse::fromEntity)
                .toList();
    }

    @Override
    public List<WorkspaceInvitationResponse> getInvitationHistory(String callerId, String profileId, String workspaceId, InvitationStatus statusFilter) {
        // Xác nhận nested route đúng ngữ nghĩa, cùng cách inviteToWorkspaceViaProfile (B1) làm.
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (!profileId.equals(workspace.getProfileId())) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }

        // Cùng bậc quyền với mời/thu hồi lời mời (B2/B3) — ADMIN+, khác B4 (roster) cho phép mọi member.
        workspaceAccessService.verifyAccess(callerId, workspaceId, WorkspaceRole.ADMIN);

        List<WorkspaceInvitation> invitations = statusFilter == null
                ? workspaceInvitationRepository.findByWorkspaceIdOrderByCreatedAtDesc(workspaceId)
                : workspaceInvitationRepository.findByWorkspaceIdAndStatusOrderByCreatedAtDesc(workspaceId, statusFilter);

        return invitations.stream()
                .map(WorkspaceInvitationResponse::fromEntity)
                .toList();
    }

    private void upsertWorkspaceMember(String userId, String workspaceId, WorkspaceRole role) {
        workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, workspaceId).ifPresentOrElse(
                existing -> {
                    existing.setRole(role);
                    workspaceMemberRepository.save(existing);
                },
                () -> workspaceMemberRepository.save(WorkspaceMember.builder()
                        .userId(userId)
                        .workspaceId(workspaceId)
                        .role(role)
                        .build())
        );
    }

    private void upsertProfileAccess(String userId, String profileId, ProfileRole role) {
        profileAccessRepository.findByUserIdAndProfileId(userId, profileId).ifPresentOrElse(
                existing -> {
                    existing.setRole(role);
                    profileAccessRepository.save(existing);
                },
                () -> profileAccessRepository.save(ProfileAccess.builder()
                        .userId(userId)
                        .profileId(profileId)
                        .role(role)
                        .build())
        );
    }

    private void notifyInviterOfResponse(WorkspaceInvitation invitation, Workspace workspace, String targetId, boolean accepted) {
        User inviter = userRepository.findById(invitation.getInvitedById()).orElse(null);
        User target = userRepository.findById(targetId).orElse(null);
        if (inviter == null || target == null) {
            return;
        }

        NotificationType type = accepted
                ? NotificationType.WORKSPACE_INVITATION_ACCEPTED
                : NotificationType.WORKSPACE_INVITATION_DECLINED;
        String action = accepted ? "đã chấp nhận" : "đã từ chối";

        emailService.sendWorkspaceInvitationRespondedEmail(inviter.getEmail(), workspace.getName(), target.getUsername(), accepted);

        notificationRepository.save(Notification.builder()
                .userId(inviter.getId())
                .type(type)
                .title(target.getUsername() + " " + action + " lời mời")
                .body(target.getUsername() + " " + action + " lời mời tham gia workspace " + workspace.getName() + ".")
                .actorId(targetId)
                .build());
    }
}
