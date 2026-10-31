package xyz.hustlytasker.tenant.service.impl;

import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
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
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceInvitationService;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
    /** QA S6 (BUG-S6-005): names the agency a pending invitation belongs to. */
    private final ProfileRepository profileRepository;
    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ProfileAccessService profileAccessService;
    private final RateLimitService rateLimitService;
    /**
     * QA S6 (BUG-S6-008) — the Activity log reads the {@code AuditLog} table; everything here only ever wrote to the
     * {@code AUTH_AUDIT} logger, which lands in a log FILE. So adding a member and every invitation step happened with
     * no trace on the page that exists to show exactly that. Same port the rest of this module uses.
     */
    private final xyz.hustlytasker.common.audit.AuditPort tenantAuditPort;
    private final EmailService emailService;
    /**
     * F12 Giai đoạn C — cổng gác preference. Hai chỗ trong file này gửi thư kèm thông báo (thư mời, và
     * thư báo đã chấp nhận/từ chối) và cả hai trước F12 đều bắn vô điều kiện.
     */
    private final NotificationEmailGate notificationEmailGate;
    private final InvitationLazyExpiryWriter invitationLazyExpiryWriter;
    private final ProfileQuotaPort profileQuotaPort;
    /**
     * OC D6 (OPEN_ITEMS N11, F05 A9): bốn QUYẾT ĐỊNH "lời mời còn hạn không" (mời lại, nhận, từ chối, danh sách đang chờ) đọc
     * bean {@code Clock}; hai chỗ chỉ đóng dấu {@code respondedAt} (thu hồi, thêm thẳng) cố ý giữ {@code LocalDateTime.now()}.
     */
    private final java.time.Clock clock;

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
        // Audit 2026-09-12: + OWNER — bản cũ chỉ soi ADMIN nên workspace ADMIN mời thẳng role=OWNER là lọt (direct-add
        // ghi OWNER ngay, nhánh PENDING ghi OWNER lúc accept). Cùng điều kiện changeMemberRole đã có từ F03-1.
        if (request.getRole() == WorkspaceRole.ADMIN || request.getRole() == WorkspaceRole.OWNER) {
            profileAccessService.verifyAccess(callerId, workspace.getProfileId(), ProfileRole.OWNER);
        }

        // F17 F: mời là đường GHI (tạo WorkspaceInvitation, gửi thư) — khoá theo gói. Ghế được TIÊU ở acceptInvitation
        // (assertCanAddSeat), không phải ở đây — hai ô khác nhau của bảng rule × path.
        profileQuotaPort.assertWriteAllowed(workspace.getProfileId());

        // Bước 4: rate limit caller — 40 lời mời/giờ, không giới hạn theo 1 workspace cụ thể.
        if (!rateLimitService.isInviteCallerAllowed(callerId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        // Bước 5: tìm target theo email/username — không tồn tại thì lộ lỗi rõ ràng (chấp nhận có
        // chủ đích, xem B2 bước 5 trong F03_MEMBERSHIP_INVITE_CHECKLIST.md).
        // OC D3 (OPEN_ITEMS N56): đăng ký lưu email/username đã `toLowerCase().trim()` và đăng nhập cũng chuẩn hoá chuỗi
        // nhập (AuthServiceImpl) — JPQL so khớp tuyệt đối, nên đường mời phải chuẩn hoá y hệt, không thì "  User@Mail.com "
        // nhận 404 dù đăng nhập bằng đúng chuỗi đó vẫn được.
        String identifier = request.getUsernameOrEmail().trim().toLowerCase();
        User target = userRepository.findByEmailOrUsername(identifier)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // Bước 6: rate limit cặp (workspace, target) — 5 lời mời/24h, chống spam 1 người bị mời liên tục.
        if (!rateLimitService.isInviteTargetAllowed(workspaceId, target.getId())) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        // Bước 7: đã là member -> idempotent, lỗi rõ ràng. Agency invites (V109): someone who is only here because of an
        // assignment is not "already invited": inviting them to the folder is what makes them a full member of it.
        Optional<WorkspaceMember> alreadyMember = workspaceMemberRepository.findByUserIdAndWorkspaceId(target.getId(), workspaceId);
        if (alreadyMember.isPresent()) {
            if (!alreadyMember.get().seesOnlyAssignedTasks()) {
                throw new AppException(ErrorCode.WORKSPACE_ALREADY_MEMBER);
            }
            return makeFullMember(callerId, workspace, target, alreadyMember.get(), request);
        }

        // F03-3: đọc luôn ProfileAccess thay vì chỉ hỏi exists() — rule "CLIENT không được vào
        // Workspace" trước đây chỉ enforce ở nhánh accept (C1 bước 5), trong khi nhánh direct-add
        // (nhanh hơn, không qua PENDING, không ai bấm accept) bỏ trống hoàn toàn.
        Optional<ProfileAccess> targetProfileAccess =
                profileAccessRepository.findByUserIdAndProfileId(target.getId(), workspace.getProfileId());
        if (targetProfileAccess.map(pa -> pa.getRole() == ProfileRole.CLIENT).orElse(false)) {
            throw new AppException(ErrorCode.INVITATION_TARGET_IS_CLIENT);
        }

        InviteToWorkspaceResponse response;
        if (targetProfileAccess.isPresent()) {
            // Bước 8: direct add — không qua PENDING.
            response = directAdd(callerId, workspace, target, request);
        } else {
            // Bước 9: tạo mới hoặc re-invite nếu đã có PENDING cùng cặp.
            response = createOrReinvite(callerId, workspace, target, request);
        }

        return response;
    }

    /** The person keeps their row (joinedAt, access grants) and becomes a member like any other. No PENDING: they are already here. */
    private InviteToWorkspaceResponse makeFullMember(String callerId, Workspace workspace, User target, WorkspaceMember member,
                                                     InviteToWorkspaceRequest request) {
        member.setAssignedOnly(false);
        member.setRole(request.getRole());
        workspaceMemberRepository.save(member);

        AUDIT_LOG.info("event=MEMBER_JOINED userId={} workspaceId={} invitedById={} role={} fromAssignedOnly=true",
                target.getId(), workspace.getId(), callerId, request.getRole());
        auditMembership(workspace, callerId, "member.added", "WorkspaceMember", target.getId());
        notifyTarget(target, workspace, callerId,
                "You were added to " + workspace.getName(),
                "You were added straight to the folder " + workspace.getName() + ".",
                request.getMessage());

        return InviteToWorkspaceResponse.builder()
                .directAdd(true)
                .reinvite(false)
                .memberId(member.getId())
                .build();
    }

    private InviteToWorkspaceResponse directAdd(String callerId, Workspace workspace, User target, InviteToWorkspaceRequest request) {
        WorkspaceRole role = request.getRole();
        WorkspaceMember member = workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(target.getId())
                .workspaceId(workspace.getId())
                .role(role)
                .build());

        // F03-4 (b): target vừa vào workspace bằng đường direct-add, nên mọi lời mời PENDING cũ cho
        // đúng cặp (workspace, user) này phải chết theo. Nếu để lại, target accept lời mời cũ sau đó
        // sẽ ghi đè role vừa cấp ở đây — đường vòng qua cả ensureNotLastOwner (bước 7 chỉ chặn TẠO
        // MỚI lời mời cho người đã là member, không dọn cái đã tồn tại).
        workspaceInvitationRepository
                .findByWorkspaceIdAndInvitedUserIdAndStatus(workspace.getId(), target.getId(), InvitationStatus.PENDING)
                .ifPresent(stale -> {
                    stale.setStatus(InvitationStatus.REVOKED);
                    stale.setRespondedAt(LocalDateTime.now());
                    workspaceInvitationRepository.save(stale);
                    AUDIT_LOG.info("event=INVITATION_REVOKED invitationId={} workspaceId={} by userId={} reason=DIRECT_ADD",
                            stale.getId(), workspace.getId(), callerId);
                });

        // Bước 10: MEMBER_JOINED (không phải MEMBER_INVITED) vì không đi qua trạng thái PENDING.
        AUDIT_LOG.info("event=MEMBER_JOINED userId={} workspaceId={} invitedById={} role={} directAdd=true",
                target.getId(), workspace.getId(), callerId, role);
        auditMembership(workspace, callerId, "member.added", "WorkspaceMember", target.getId());

        // Bước 11: email + notification row (B0) — cùng profile nên không có "lời mời" thật, nhưng vẫn
        // báo cho target biết họ vừa được thêm vào workspace.
        // QA S5 (BUG-S5-001): giao diện là tiếng Anh. Hai câu này là chuỗi tiếng Việt duy nhất còn lại của đường mời —
        // nhánh lời mời thật (createOrReinvite) vẫn luôn tiếng Anh — nên 4 người được thêm vào folder đều nhận chuông
        // tiếng Việt. Dùng "folder", đúng từ người dùng thấy trên màn hình, như nhánh kia.
        notifyTarget(target, workspace, callerId,
                "You were added to " + workspace.getName(),
                "You were added straight to the folder " + workspace.getName() + ".",
                request.getMessage());

        return InviteToWorkspaceResponse.builder()
                .directAdd(true)
                .reinvite(false)
                .memberId(member.getId())
                .build();
    }

    private InviteToWorkspaceResponse createOrReinvite(String callerId, Workspace workspace, User target, InviteToWorkspaceRequest request) {
        Optional<WorkspaceInvitation> existingOpt = workspaceInvitationRepository
                .findByWorkspaceIdAndInvitedUserIdAndStatus(workspace.getId(), target.getId(), InvitationStatus.PENDING);

        LocalDateTime now = LocalDateTime.now(clock);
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
                // tạo dòng mới — nếu không, unique partial "một PENDING mỗi cặp (workspaceId, invitedUserId)"
                // (V50, OC D1/N54; trước đó V1 phủ mọi status) sẽ đụng nhau vì cả 2 dòng đều PENDING lúc insert.
                // Từ V50, UPDATE về EXPIRED không còn va hàng EXPIRED cũ của cùng cặp (N54 (1)).
                // Bug thật bắt được lúc chạy test Giai đoạn F (không phải compile): dùng save() thường ở
                // đây (thay vì saveAndFlush()) khiến UPDATE này chỉ được stage trong persistence context,
                // chưa thật sự chạy. saveAndFlush() ở INSERT bên dưới flush TOÀN BỘ context — nhưng
                // Hibernate mặc định thực thi mọi EntityInsertAction trước EntityUpdateAction trong cùng 1
                // flush (bất kể thứ tự gọi trong code), nên INSERT dòng PENDING mới chạy trước UPDATE dòng
                // cũ về EXPIRED, va unique partial PENDING ngay tại INSERT.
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
            // Backstop DB-level (unique partial WHERE status='PENDING', V50 — thay unique V1 phủ mọi status, xem A8)
            // cho race giữa 2 request cùng lúc đều pass qua bước check ở trên rồi cùng insert. Chỉ hai hàng PENDING
            // cùng cặp mới tới được đây; hàng lịch sử DECLINED/EXPIRED/REVOKED trùng nhau không còn va (OC D1, N54).
            throw new AppException(ErrorCode.INVITATION_RACE_CONFLICT);
        }

        // Bước 10: MEMBER_INVITED.
        AUDIT_LOG.info("event=MEMBER_INVITED userId={} workspaceId={} invitedById={} role={} reinvite={}",
                target.getId(), workspace.getId(), callerId, request.getRole(), reinvite);
        auditMembership(workspace, callerId, reinvite ? "member.invite_resent" : "member.invited",
                "WorkspaceInvitation", invitation.getId());

        // Bước 11: email + notification row (B0).
        notifyTarget(target, workspace, callerId,
                "Invitation to join " + workspace.getName(),
                "You have been invited to join the folder " + workspace.getName() + ".",
                request.getMessage());

        return InviteToWorkspaceResponse.builder()
                .directAdd(false)
                .reinvite(reinvite)
                .invitationId(invitation.getId())
                .build();
    }

    // F03-5: `message` là lời nhắn của người mời — đã được validate @Size(max=500) và lưu xuống DB,
    // nhưng trước đây truyền cứng null xuống email nên người được mời không bao giờ đọc được.
    private void notifyTarget(User target, Workspace workspace, String inviterId, String title, String body, String message) {
        String inviterUsername = userRepository.findById(inviterId).map(User::getUsername).orElse(inviterId);

        // F12 retrofit (4/5). Thứ tự ĐỔI: trước đây thư đi TRƯỚC rồi mới ghi dòng Notification; nay
        // dòng phải tồn tại (và đã flush) trước, vì cổng email tuyển quyền gửi bằng một câu UPDATE theo
        // id của chính nó (claimForEmail). Ghi trước-gửi sau cũng đúng chiều an toàn hơn: chuông là thứ
        // người dùng còn xem lại được, lá thư thì không.
        // Bell icon/real-time mà comment B0 cũ ghi TODO(P7): chuông đã có từ F12 Giai đoạn C; đẩy
        // realtime tới chuông vẫn là khoảng trống CÓ TÊN (D2) — chuông poll 30 giây.
        Notification saved = notificationRepository.saveAndFlush(Notification.builder()
                .userId(target.getId())
                .type(NotificationType.WORKSPACE_INVITATION_RECEIVED)
                .title(title)
                .body(body)
                .actorId(inviterId)
                .build());

        // Nội dung thư giữ NGUYÊN — chỉ thêm lớp gác preference.
        notificationEmailGate.maybeSend(saved, email ->
                emailService.sendWorkspaceInvitationEmail(email, workspace.getName(), inviterUsername, message));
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
        // AF A3: thu hồi lời mời là "giải phóng" — mở kể cả khi LOCKED (cùng luật removeMember).
        workspaceAccessService.verifyAccessIgnoringLock(callerId, workspaceId, WorkspaceRole.ADMIN);

        // Ưu tiên 2: lọc workspaceId ngay trong query (findByIdAndWorkspaceId) thay vì fetch-rồi-filter
        // bằng Java như trước — cùng khuôn probe pattern IDOR với TaskRepository.
        WorkspaceInvitation invitation = workspaceInvitationRepository.findByIdAndWorkspaceId(invitationId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.INVITATION_NOT_FOUND));

        // Idempotent: chỉ áp dụng khi đang PENDING, giống nguyên tắc soft-delete idempotent của F02 D3.
        if (invitation.getStatus() != InvitationStatus.PENDING) {
            return;
        }

        invitation.setStatus(InvitationStatus.REVOKED);
        invitation.setRespondedAt(LocalDateTime.now());
        workspaceInvitationRepository.save(invitation);

        AUDIT_LOG.info("event=INVITATION_REVOKED invitationId={} workspaceId={} by userId={}", invitationId, workspaceId, callerId);
        workspaceRepository.findById(workspaceId).ifPresent(ws ->
                auditMembership(ws, callerId, "member.invite_revoked", "WorkspaceInvitation", invitationId));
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
        LocalDateTime now = LocalDateTime.now(clock);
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
        // AF A2.3 (OPEN_ITEMS N44 (3)): nhận lời mời là đường GHI (thêm member + ProfileAccess) — kiểm KHOÁ TRƯỚC kiểm GHẾ:
        // profile LOCKED trước đây ném lỗi ghế (hoặc cho qua khi không có trần) thay vì nói thẳng "gói đã khoá".
        profileQuotaPort.assertWriteAllowed(workspace.getProfileId());
        boolean callerIsClient = profileAccessRepository.findByUserIdAndProfileId(callerId, workspace.getProfileId())
                .map(pa -> pa.getRole() == ProfileRole.CLIENT)
                .orElse(false);
        // F17 E: ghế được TIÊU ở đây (legacy checkSeatCap: "chỗ ghế được tiêu, không chỉ chỗ mời"). Một người đã có
        // ProfileAccess trên profile này không tiêu thêm ghế (ghế = User duy nhất toàn pool); CLIENT không ăn ghế.
        if (!callerIsClient && profileAccessRepository.findByUserIdAndProfileId(callerId, workspace.getProfileId()).isEmpty()) {
            profileQuotaPort.assertCanAddSeat(workspace.getProfileId());
        }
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
        auditMembership(workspace, callerId, "member.joined", "WorkspaceMember", callerId);
        notifyInviterOfResponse(invitation, workspace, callerId, true);

        // Bước 9.
        return AcceptInvitationResponse.builder()
                .scope(xyz.hustlytasker.tenant.entity.InvitationScope.FOLDER)
                .workspaceId(workspace.getId())
                .workspaceName(workspace.getName())
                .profileId(workspace.getProfileId())
                .profileName(profileRepository.findById(workspace.getProfileId()).map(Profile::getName).orElse(null))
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
        LocalDateTime now = LocalDateTime.now(clock);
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
        workspaceRepository.findById(invitation.getWorkspaceId()).ifPresent(ws ->
                auditMembership(ws, callerId, "member.invite_declined", "WorkspaceInvitation", invitationId));

        // Workspace có thể đã bị hard-delete (F02 F) trong lúc invitation vẫn PENDING — bỏ qua
        // notify (không phải lỗi nghiệp vụ, decline vẫn phải thành công) nếu không tìm thấy.
        workspaceRepository.findById(invitation.getWorkspaceId())
                .ifPresent(workspace -> notifyInviterOfResponse(invitation, workspace, callerId, false));
    }

    @Override
    @Transactional(readOnly = true)
    public List<WorkspaceInvitationResponse> getMyPendingInvitations(String callerId) {
        // F0 lazy-check: lọc expiresAt > now ngay trong query, không chỉ dựa vào status='PENDING'.
        return workspaceInvitationRepository
                .findByInvitedUserIdAndStatusAndExpiresAtAfter(callerId, InvitationStatus.PENDING, LocalDateTime.now(clock))
                .stream()
                // QA S6 (BUG-S6-005): the invitee cannot look any of this up — they are not in that folder, nor in that
                // agency. Without it the card asks them to accept or decline knowing only the role and the expiry.
                .map(this::withInviteeContext)
                .toList();
    }

    /** One pending invitation as its recipient sees it: the folder, its agency and who asked. */
    private WorkspaceInvitationResponse withInviteeContext(WorkspaceInvitation invitation) {
        Workspace workspace = workspaceRepository.findById(invitation.getWorkspaceId()).orElse(null);
        String profileName = workspace == null ? null : profileRepository.findById(workspace.getProfileId())
                .map(Profile::getName).orElse(null);
        String invitedByName = invitation.getInvitedById() == null ? null
                : userRepository.findById(invitation.getInvitedById()).map(WorkspaceInvitationServiceImpl::displayNameOf).orElse(null);
        return WorkspaceInvitationResponse.forInvitee(invitation, workspace == null ? null : workspace.getName(),
                workspace == null ? null : workspace.getProfileId(), profileName, invitedByName);
    }

    /** Someone's own name when they have set one, else their username. */
    private static String displayNameOf(User user) {
        return user.getDisplayName() != null && !user.getDisplayName().isBlank() ? user.getDisplayName() : user.getUsername();
    }

    @Override
    @Transactional(readOnly = true)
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

        // QA S6 (BUG-S6-004): name the invitee on the row. The page cannot do it — an invitee is precisely someone the
        // member roster does not hold — so it printed the raw user id and its search matched nothing. One query for the
        // whole page, by id, with no regard for membership: that is the point.
        Map<String, User> invitees = usersById(invitations.stream().map(WorkspaceInvitation::getInvitedUserId).toList());

        return invitations.stream()
                .map(invitation -> WorkspaceInvitationResponse.fromEntity(
                        invitation, invitees.get(invitation.getInvitedUserId())))
                .toList();
    }

    /** The users behind a page of invitations, by id; ids that no longer resolve are simply absent. */
    private Map<String, User> usersById(List<String> userIds) {
        List<String> ids = userIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<String, User> byId = new HashMap<>();
        for (User user : userRepository.findAllById(ids)) {
            byId.put(user.getId(), user);
        }
        return byId;
    }

    /**
     * One Activity-log row for a membership or invitation event (QA S6, BUG-S6-008). Best-effort on purpose: an audit
     * write must never roll back the membership change it describes (P7-8), which is why it is swallowed here and the
     * {@code AUTH_AUDIT} line above it stays as the second record.
     */
    private void auditMembership(Workspace workspace, String actorUserId, String action, String targetType, String targetId) {
        try {
            tenantAuditPort.record(workspace.getId(), workspace.getProfileId(), actorUserId, action, targetType, targetId);
        } catch (RuntimeException e) {
            log.warn("membership.audit_write_failed action={} workspaceId={} targetId={}", action, workspace.getId(), targetId, e);
        }
    }

    // F03-4 (a): chỉ nâng, không bao giờ hạ cấp — thống nhất với upsertProfileAccess của E2
    // (CrossTeamAccessServiceImpl), nơi đã cố ý "giữ nguyên role hiện có, không hạ cấp". Trước khi
    // sửa, accept 1 lời mời cũ ghi đè thẳng role hiện tại: accept W2 (MEMBER) sau W1 (ADMIN) hạ
    // ProfileAccess về USER, và tệ hơn là hạ đúng OWNER cuối của workspace xuống MEMBER mà không hề
    // chạm vào ensureNotLastOwner.
    private void upsertWorkspaceMember(String userId, String workspaceId, WorkspaceRole role) {
        workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, workspaceId).ifPresentOrElse(
                existing -> {
                    boolean raises = role.outranks(existing.getRole());
                    // Accepting a folder invite makes a full member of someone who was here through an assignment (V109).
                    if (raises || existing.isAssignedOnly()) {
                        if (raises) {
                            existing.setRole(role);
                        }
                        existing.setAssignedOnly(false);
                        workspaceMemberRepository.save(existing);
                    }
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
                    if (role.outranks(existing.getRole())) {
                        existing.setRole(role);
                        profileAccessRepository.save(existing);
                    }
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
        String action = accepted ? "accepted" : "declined";

        // F12 retrofit (5/5) — ghi trước, gửi sau. Xem notifyTarget về lý do thứ tự đổi.
        Notification saved = notificationRepository.saveAndFlush(Notification.builder()
                .userId(inviter.getId())
                .type(type)
                .title(target.getUsername() + " " + action + " your invitation")
                .body(target.getUsername() + " " + action + " the invitation to join the folder " + workspace.getName() + ".")
                .actorId(targetId)
                .build());

        notificationEmailGate.maybeSend(saved, email ->
                emailService.sendWorkspaceInvitationRespondedEmail(
                        email, workspace.getName(), target.getUsername(), accepted));
    }
}
