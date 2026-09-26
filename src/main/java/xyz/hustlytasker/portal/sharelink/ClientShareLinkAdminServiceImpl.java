package xyz.hustlytasker.portal.sharelink;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.repository.ClientShareLinkUnlockRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;

import java.time.LocalDateTime;
import java.util.List;

/**
 * F15 D1 — implementation duy nhất của {@link ClientShareLinkAdminService}. {@code AuditLogService} được
 * gọi trực tiếp (cùng module {@code portal}, không cần khai thêm allowedDependencies) — đúng lý do §1
 * "Answerable" của checklist: đây là {@code portal} tự ghi audit cho hành động ghi vào ĐÚNG bảng của mình,
 * khác với {@code crm} gọi {@code portal::audit} từ NGOÀI module cho các hành động {@code crm.client_*}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientShareLinkAdminServiceImpl implements ClientShareLinkAdminService {

    private static final String ACTIVE_STATUS = "ACTIVE";

    private final ClientShareLinkRepository clientShareLinkRepository;
    private final ClientShareLinkUnlockRepository clientShareLinkUnlockRepository;
    private final ClientRepository clientRepository;
    private final AuditLogService auditLogService;
    private final PasswordEncoder passwordEncoder;

    @Override
    @Transactional
    public CreatedShareLink createClientShareLink(Integer clientId, String profileId, String createdById,
                                                  LinkAccess access) {
        Client client = clientRepository.findByIdAndStatusAndProfileId(clientId, ACTIVE_STATUS, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));

        String rawToken = PortalTokenHasher.generate();
        ClientShareLink link = ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(rawToken))
                .clientId(client.getId())
                .profileId(profileId)
                .createdById(createdById)
                .createdAt(LocalDateTime.now())
                .allowVideoComments(access.canComment())
                .canApprove(access.canApprove())
                .expiresAt(access.expiresAt())
                .guestEmail(access.guestEmail())
                .build();
        link = clientShareLinkRepository.save(link);

        // P7 F1 — best-effort: audit hỏng KHÔNG được kéo theo rollback nghiệp vụ. Khối try/catch này chỉ
        // có tác dụng vì record() là REQUIRES_NEW (P7-15) — trước đó INSERT chạy lúc flush, sau khi catch
        // đã đóng. Bỏ REQUIRES_NEW đi thì dòng này lặng lẽ mất tác dụng mà không test nào đỏ.
        try {
            auditLogService.record(null, profileId, createdById,
            "crm.share_link_created", "ClientShareLink", link.getId());
        } catch (RuntimeException e) {
            log.warn("crm.share_link.audit_write_failed action=created", e);
        }

        return new CreatedShareLink(rawToken, toView(link));
    }

    @Override
    @Transactional
    public void revokeClientShareLink(String linkId, String profileId, String revokedById) {
        ClientShareLink link = clientShareLinkRepository.findByIdAndProfileId(linkId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_SHARE_LINK_NOT_FOUND));
        if (link.getRevokedAt() != null) {
            throw new AppException(ErrorCode.CRM_SHARE_LINK_ALREADY_REVOKED);
        }
        link.setRevokedAt(LocalDateTime.now());

        // P7 F1 — BỌC, và đây là chỗ luật (javadoc AuditLogService) cho câu trả lời KHÁC với trực giác.
        // "Không có đường un-revoke" nghe như một action không hoàn tác được ⇒ phải để ném. Nhưng vế (a)
        // hỏi khác: hành động này có mất vết không? Không — hàng ClientShareLink ở lại nguyên, và
        // revokedAt CHÍNH LÀ vết. Mất dòng audit thì vẫn đọc được ra "link này đã bị thu hồi, lúc nào".
        // Khác hẳn payroll.payment_reverted, nơi hàng bị xoá cứng và không còn gì để đọc.
        // Khối try/catch này chỉ có tác dụng vì record() là REQUIRES_NEW (P7-15) — trước đó INSERT chạy
        // lúc flush, sau khi catch đã đóng. Bỏ REQUIRES_NEW thì nó lặng lẽ mất tác dụng.
        try {
            auditLogService.record(null, profileId, revokedById,
            "crm.share_link_revoked", "ClientShareLink", linkId);
        } catch (RuntimeException e) {
            log.warn("crm.share_link.audit_write_failed action=revoked", e);
        }
    }

    /**
     * H7 — xem javadoc interface. Không kiểm {@code revokedAt}: đặt mật khẩu cho một link đã thu hồi là
     * vô hại (link đó đã chết ở tầng cao hơn) và chặn nó sẽ đẻ ra một mã lỗi thứ ba mà không bảo vệ
     * thêm gì — khác {@link #revokeClientShareLink}, nơi "đã thu hồi rồi" là một trạng thái người dùng
     * cần biết vì họ vừa định làm đúng việc đó.
     */
    @Override
    @Transactional
    public void setClientShareLinkPassphrase(String linkId, String profileId, String rawPassphrase,
                                             String actorUserId) {
        ClientShareLink link = clientShareLinkRepository.findByIdAndProfileId(linkId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_SHARE_LINK_NOT_FOUND));

        boolean clearing = rawPassphrase == null || rawPassphrase.isBlank();
        // VX-R08: the brand's rule outranks the link. Clearing here would leave a link the gate then refuses to open,
        // which reads as a broken link rather than a policy — so refuse the clear and say why.
        if (clearing && clientRepository.findById(link.getClientId())
                .map(c -> Boolean.TRUE.equals(c.getRequireLinkPassword())).orElse(false)) {
            throw new AppException(ErrorCode.CLIENT_REQUIRES_LINK_PASSWORD);
        }
        link.setPassphraseHash(clearing ? null : passwordEncoder.encode(rawPassphrase));
        // OC A7 (OPEN_ITEMS N47-11 (b)): unlock sống 24h và không gắn với hash nào — không xoá thì người đã biết mật khẩu
        // cũ vẫn vào được tới hết hạn, tức "đổi mật khẩu" không đuổi được ai. Cả hai nhánh (đặt, gỡ) đều xoá.
        int unlocksDropped = clientShareLinkUnlockRepository.deleteByClientShareLinkId(linkId);
        log.info("crm.share_link.passphrase_changed linkId={} cleared={} unlocksDropped={}", linkId, clearing, unlocksDropped);

        // Hai action riêng, không một action kèm cờ: một dòng audit phải đọc được mà không cần tra
        // thêm gì, và "ai đó đã GỠ mật khẩu của link này" là sự kiện đáng tìm bằng grep hơn hẳn.
        // P7 F1 — best-effort: audit hỏng KHÔNG được kéo theo rollback nghiệp vụ. Khối try/catch này chỉ
        // có tác dụng vì record() là REQUIRES_NEW (P7-15) — trước đó INSERT chạy lúc flush, sau khi catch
        // đã đóng. Bỏ REQUIRES_NEW đi thì dòng này lặng lẽ mất tác dụng mà không test nào đỏ.
        try {
            auditLogService.record(null, profileId, actorUserId,
            clearing ? "crm.share_link_passphrase_cleared" : "crm.share_link_passphrase_set",
            "ClientShareLink", linkId);
        } catch (RuntimeException e) {
            log.warn("crm.share_link.audit_write_failed action=passphrase", e);
        }
    }

    @Override
    @Transactional
    public ShareLinkView updateClientShareLinkAccess(String linkId, String profileId, LinkAccess access,
                                                     boolean keepExpiry, String actorUserId) {
        ClientShareLink link = clientShareLinkRepository.findByIdAndProfileId(linkId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_SHARE_LINK_NOT_FOUND));
        if (link.getRevokedAt() != null) {
            throw new AppException(ErrorCode.CRM_SHARE_LINK_ALREADY_REVOKED);
        }
        link.setAllowVideoComments(access.canComment());
        link.setCanApprove(access.canApprove());
        if (!keepExpiry) {
            link.setExpiresAt(access.expiresAt());
        }
        link = clientShareLinkRepository.save(link);
        // Best-effort like the other link actions (REQUIRES_NEW audit — see createClientShareLink).
        try {
            auditLogService.record(null, profileId, actorUserId,
                    "crm.share_link_access_changed", "ClientShareLink", linkId);
        } catch (RuntimeException e) {
            log.warn("crm.share_link.audit_write_failed action=access", e);
        }
        return toView(link);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ShareLinkView> listClientShareLinks(Integer clientId, String profileId) {
        return clientShareLinkRepository.findByClientIdAndProfileIdOrderByCreatedAtDesc(clientId, profileId)
                .stream()
                .map(this::toView)
                .toList();
    }

    private ShareLinkView toView(ClientShareLink link) {
        return new ShareLinkView(
                link.getId(),
                link.getClientId(),
                link.getProfileId(),
                link.getCreatedById(),
                link.getCreatedAt(),
                link.getRevokedAt(),
                link.getExpiresAt(),
                link.getLastAccessedAt(),
                link.getAccessCount(),
                link.isAllowVideoComments(),
                link.isCanApprove(),
                link.getGuestEmail(),
                link.getPassphraseHash() != null
        );
    }
}
