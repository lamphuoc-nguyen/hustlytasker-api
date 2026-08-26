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
}
