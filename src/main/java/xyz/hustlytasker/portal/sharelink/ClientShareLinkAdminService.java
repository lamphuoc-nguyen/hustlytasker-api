package xyz.hustlytasker.portal.sharelink;

import java.time.LocalDateTime;
import java.util.List;

/**
 * F15 D1 (2026-09-01) — cổng ghi/đọc DUY NHẤT phía admin vào {@code ClientShareLink}. {@code portal} sở
 * hữu bảng này từ F09 (đọc-only tới nay, chỉ có {@code resolveShareToken} phía khách); {@code crm}
 * (ShareLinkActions) là caller ĐẦU TIÊN mở đường GHI. Xem javadoc package về vì sao {@code portal} tự
 * implement interface này thay vì đảo chiều như {@code portal::invoice}.
 *
 * <p><b>Ranh giới với gate của {@code crm}</b>: {@code isSessionLive}/{@code canManageShareLinks}
 * (msg#22, D4 — chưa có lời giải) và {@code gateShareLinkAdmin} (msg#34) là việc của
 * {@code ShareLinkActions} (module {@code crm}) TRƯỚC khi gọi bất kỳ method nào ở đây — cùng nguyên tắc
 * "cổng ghi không phải cổng validate quyền" mà {@code ClientBillingService}/{@code ClientAdminService} đã
 * dùng. Method ở đây chỉ đảm nhiệm phần còn lại mà {@code portal} tự đủ thẩm quyền quyết định vì đang đọc/
 * ghi đúng bảng của chính nó: {@code client.findFirst(id, profileId, status ACTIVE)} (msg#26 — dùng lại
 * {@code ClientRepository.findByIdAndStatusAndProfileId} sẵn có từ F09/F14), sinh/băm token, ghi
 * {@code AuditLog} qua {@code portal::audit} nội bộ (cùng module, không cần khai thêm allowedDependencies).
 */
public interface ClientShareLinkAdminService {

    /**
     * msg#21/#26-31 — tạo một {@code ClientShareLink} mới cho {@code clientId} trong {@code profileId}.
     * Ném {@code CRM_CLIENT_NOT_FOUND_IN_PROFILE} nếu client không tồn tại/không ACTIVE/không thuộc đúng
     * profile này (msg#27, một mã cho cả ba lý do — đúng nguyên tắc IDOR-generic của cả dự án).
     *
     * <p>{@link CreatedShareLink#rawToken()} chỉ tồn tại trong giá trị trả về của LẦN GỌI NÀY — cùng
     * nguyên tắc "hiển thị đúng 1 lần, không lưu bản gốc" (msg#31) đã áp dụng cho token guest ở F08.
     */
    default CreatedShareLink createClientShareLink(Integer clientId, String profileId, String createdById) {
        return createClientShareLink(clientId, profileId, createdById, LinkAccess.FULL);
    }

    /** VX-D28 — the same, with what the link lets its holder do, until when, and (for a guest) whom it was sent to. */
    CreatedShareLink createClientShareLink(Integer clientId, String profileId, String createdById, LinkAccess access);

    /**
     * VX-D28 — change what an existing, unrevoked link grants and until when ({@code guestEmail} is ignored: a link
     * doesn't change hands). {@code CRM_SHARE_LINK_NOT_FOUND} across profiles, {@code CRM_SHARE_LINK_ALREADY_REVOKED}
     * for a revoked one. {@code keepExpiry} leaves {@code expiresAt} as it is (a role change alone).
     */
    ShareLinkView updateClientShareLinkAccess(String linkId, String profileId, LinkAccess access, boolean keepExpiry,
                                              String actorUserId);

    /**
     * What a link lets its holder do. {@code canComment} is the row's {@code allowVideoComments}. {@code expiresAt}
     * null = never expires.
     */
    record LinkAccess(boolean canComment, boolean canApprove, LocalDateTime expiresAt, String guestEmail) {
        /** Every link before VX-D28: comment and approve, no expiry, not a guest's. */
        public static final LinkAccess FULL = new LinkAccess(true, true, null, null);
    }

    /**
     * msg#33/#36-41 — thu hồi hiệu lực NGAY LẬP TỨC (msg#41). Chống cross-profile bằng cách tra theo
     * {@code (id, profileId)} thay vì chỉ {@code id} (msg#36). Ném {@code CRM_SHARE_LINK_NOT_FOUND} nếu
     * không tra được theo cặp đó, {@code CRM_SHARE_LINK_ALREADY_REVOKED} nếu {@code revokedAt} đã khác
     * null — hai mã riêng theo đúng hai nhánh {@code alt} của msg#37/#38 (không gộp như
     * {@code FINANCE_CLIENT_NOT_FOUND}, vì đây là hai chuỗi lỗi diagram vẽ khác nhau).
     */
    void revokeClientShareLink(String linkId, String profileId, String revokedById);

    /**
     * H7 (2026-09-03) — đặt hoặc gỡ mật khẩu của một link. Method GHI thứ ba của interface này, và là
     * nửa còn lại của H7: cổng ở {@code ClientShareLinkAuthServiceImpl} canh {@code passphraseHash},
     * nhưng trước lượt này <b>không code nào ghi được cột đó</b> — một cổng canh một cột vĩnh viễn
     * {@code null} là đúng cái bẫy {@code profitVND} (H4) đã mắc một lần rồi.
     *
     * <p>{@code rawPassphrase} là {@code null} hoặc rỗng ⇒ <b>gỡ mật khẩu</b> (đặt cột về {@code null}).
     * Đây là hành vi có chủ ý chứ không phải lỗi validate: người phát link phải gỡ được thứ họ đặt, và
     * một endpoint riêng chỉ để gỡ sẽ là hai đường ghi vào cùng một cột.
     *
     * <p>⚠️ <b>Đổi hoặc gỡ mật khẩu KHÔNG thu hồi các token mở khoá đã phát.</b> Chúng sống tới
     * {@code expiresAt} (mặc định 24h). Ghi ra đây vì trực giác nói ngược lại: nếu cần cắt ngay, đường
     * đúng là {@link #revokeClientShareLink} — nó chặn ở tầng trên cổng mật khẩu, nên có hiệu lực tức
     * thì với mọi phiên. Xoá theo tầng chỉ xảy ra khi hàng {@code ClientShareLink} bị xoá thật
     * ({@code ON DELETE CASCADE}), mà đường thu hồi thường dùng thì không xoá hàng nào.
     *
     * <p>Ném {@code CRM_SHARE_LINK_NOT_FOUND} nếu không tra được theo cặp {@code (id, profileId)} —
     * cùng khuôn chống cross-profile của {@link #revokeClientShareLink} (msg#36).
     */
    void setClientShareLinkPassphrase(String linkId, String profileId, String rawPassphrase, String actorUserId);

    /** msg#34's chị em — liệt kê link của một client trong đúng profile, mới nhất trước. Không throw nếu rỗng. */
    List<ShareLinkView> listClientShareLinks(Integer clientId, String profileId);

    record CreatedShareLink(String rawToken, ShareLinkView view) {
    }

    /**
     * View đọc-only của một {@code ClientShareLink} — đúng tập trường {@code crm} cần hiển thị, không
     * phải bản sao đầy đủ 21 cột (cùng khuôn {@code InvoicePortalQuery.InvoiceView} của F14). KHÔNG mang
     * {@code tokenHash} — chỉ hash mới lưu, không có lý do gì để lộ nó ra khỏi {@code portal}.
     */
    record ShareLinkView(
            String id,
            Integer clientId,
            String profileId,
            String createdById,
            LocalDateTime createdAt,
            LocalDateTime revokedAt,
            LocalDateTime expiresAt,
            LocalDateTime lastAccessedAt,
            Integer accessCount,
            boolean canComment,
            boolean canApprove,
            String guestEmail,
            /** VX-R08 — a link with no password can't open while its brand requires one. */
            boolean hasPassword
    ) {
    }
}
