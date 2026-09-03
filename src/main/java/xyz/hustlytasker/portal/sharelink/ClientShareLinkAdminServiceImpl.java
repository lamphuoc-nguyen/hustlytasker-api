package xyz.hustlytasker.portal.sharelink;

import lombok.RequiredArgsConstructor;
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
import xyz.hustlytasker.portal.util.PortalTokenHasher;

import java.time.LocalDateTime;
import java.util.List;

/**
 * F15 D1 — implementation duy nhất của {@link ClientShareLinkAdminService}. {@code AuditLogService} được
 * gọi trực tiếp (cùng module {@code portal}, không cần khai thêm allowedDependencies) — đúng lý do §1
 * "Answerable" của checklist: đây là {@code portal} tự ghi audit cho hành động ghi vào ĐÚNG bảng của mình,
 * khác với {@code crm} gọi {@code portal::audit} từ NGOÀI module cho các hành động {@code crm.client_*}.
 */
@Service
@RequiredArgsConstructor
public class ClientShareLinkAdminServiceImpl implements ClientShareLinkAdminService {

    private static final String ACTIVE_STATUS = "ACTIVE";

    private final ClientShareLinkRepository clientShareLinkRepository;
    private final ClientRepository clientRepository;
    private final AuditLogService auditLogService;
    private final PasswordEncoder passwordEncoder;

    @Override
    @Transactional
    public CreatedShareLink createClientShareLink(Integer clientId, String profileId, String createdById) {
        Client client = clientRepository.findByIdAndStatusAndProfileId(clientId, ACTIVE_STATUS, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));

        String rawToken = PortalTokenHasher.generate();
        ClientShareLink link = ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(rawToken))
                .clientId(client.getId())
                .profileId(profileId)
                .createdById(createdById)
                .createdAt(LocalDateTime.now())
                .build();
        link = clientShareLinkRepository.save(link);

        auditLogService.record(null, createdById, "crm.share_link_created", "ClientShareLink", link.getId());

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

        auditLogService.record(null, revokedById, "crm.share_link_revoked", "ClientShareLink", linkId);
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
        link.setPassphraseHash(clearing ? null : passwordEncoder.encode(rawPassphrase));

        // Hai action riêng, không một action kèm cờ: một dòng audit phải đọc được mà không cần tra
        // thêm gì, và "ai đó đã GỠ mật khẩu của link này" là sự kiện đáng tìm bằng grep hơn hẳn.
        auditLogService.record(null, actorUserId,
                clearing ? "crm.share_link_passphrase_cleared" : "crm.share_link_passphrase_set",
                "ClientShareLink", linkId);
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
                link.getAccessCount()
        );
    }
}
