package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.response.PlaybackTicketResponse;

/**
 * Bước 6 của luồng F06: phát "vé xem" cho một version đã READY.
 *
 * <p>F06 chỉ phát vé cho <b>người trong workspace</b>. Cửa dành cho khách ({@code /r/{slug}} — khách
 * không có tài khoản, vào bằng link chia sẻ) là F08 · Guest /r/ decision, và F08 sẽ dùng LẠI đúng
 * {@code MuxPlaybackTokenIssuer} này chứ không viết lại phần khoá.
 */
public interface ReviewPlaybackService {

    PlaybackTicketResponse issueTicket(String userId, String versionId);

    /**
     * F08 E1 — cùng cái vé, khác cánh cửa. {@code MuxPlaybackTokenIssuer} dùng lại NGUYÊN VẸN; chỉ
     * phần authorization phía trước là mới: cổng link chia sẻ thay cho JWT của người dùng.
     *
     * <p><b>KHÔNG đòi danh tính khách.</b> {@code resolveGuestForWrite} là guard của các đường GHI
     * (comment, quyết định); xem một video không phải hành vi ghi, và bắt khách khai tên+email chỉ
     * để bấm play là thêm một bước mà hệ cũ không có (§1.1). Thẩm quyền ở đây đúng bằng thẩm quyền
     * để mở trang: cầm một link còn sống, đã qua cổng mật khẩu nếu có.
     */
    PlaybackTicketResponse issueGuestTicket(String slug, String unlockToken, String versionId);

    /**
     * RV E4 ({@code RV-23}) — ảnh không đi qua Mux nên không có vé; đường xem là GET ký ngắn hạn tới bản gốc trên R2
     * ({@code Q-RV-11}: không resize/watermark trên VPS). Video ⇒ 1307, dùng vé playback.
     */
    xyz.hustlytasker.review.dto.response.SignedUrlResponse issueViewUrl(String userId, String versionId);

    /**
     * RV E4 — bản khách của {@link #issueViewUrl}: cổng {@code requireShare} + {@code GuestShareVersionResolver}. AF C3 (N45 (2)):
     * bản gốc chỉ khi khách tải được đúng bản đó; ngược lại preview webp — chưa có ⇒ 1341, không tạo được ⇒ 1342, không bao giờ
     * rơi về bản gốc.
     */
    xyz.hustlytasker.review.dto.response.SignedUrlResponse issueGuestViewUrl(String slug, String unlockToken, String versionId);

    /**
     * RV E3 — tải bản gốc: endpoint đầu tiên gate được {@code allowDownload} (1305) và {@code downloadOnlyWhenApproved}
     * (1306) của {@code ShareLink} — xem ghi chú E3 ở javadoc impl của {@link #issueGuestTicket}.
     */
    xyz.hustlytasker.review.dto.response.SignedUrlResponse issueGuestDownloadUrl(String slug, String unlockToken, String versionId);
}
