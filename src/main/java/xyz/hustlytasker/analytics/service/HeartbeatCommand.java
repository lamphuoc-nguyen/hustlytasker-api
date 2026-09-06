package xyz.hustlytasker.analytics.service;

/**
 * P4 {@code B4} + {@code G3} — mọi thứ một lượt nhịp tim cần, gom lại một chỗ.
 *
 * <h2>Vì sao là một record chứ không phải sáu tham số</h2>
 * Bốn trong sáu giá trị dưới đây là {@code String} và <b>không phân biệt được bằng kiểu</b>
 * ({@code userId}, {@code activeProfileId}, {@code trackingSessionId}, {@code ipAddress}). Một chữ
 * ký sáu tham số cùng kiểu là chỗ để hoán vị hai đối số mà trình biên dịch không nói gì — và ở đây
 * hoán vị {@code userId} với {@code trackingSessionId} nghĩa là ghi hiện diện dưới một khoá do
 * client cấp. Tên trường bắt buộc phải xuất hiện tại chỗ gọi.
 *
 * @param userId            người gọi, <b>luôn</b> từ {@code SecurityContext} — không bao giờ từ thân
 *                          request (msg#5, {@code AUDIT R1 — HIGH fix #16})
 * @param activeProfileId   claim {@code activeProfileId} trong JWT; {@code null} khi chưa chọn
 *                          profile — hàng phiên phân tích khi đó mang {@code profileId = null} và
 *                          <b>fail closed</b> ở mọi đường đọc
 * @param status            {@code ONLINE} hoặc {@code AWAY}; giá trị khác ném
 *                          {@code PRESENCE_STATUS_INVALID}
 * @param trackingSessionId tuỳ chọn (msg#8 là một {@code opt}); {@code null}/rỗng ⇒ bỏ qua hẳn phần
 *                          phiên phân tích, nhịp tim vẫn ghi
 * @param ipAddress         suy ra ở phía server bằng {@code IpUtil.extractClientIp}, KHÔNG lấy từ
 *                          header người gọi tự khai ({@code AUDIT HT-002})
 * @param userAgent         header {@code User-Agent} — dữ liệu do client khai, chỉ để thống kê, chưa
 *                          đường đọc nào của P4 trả nó ra ngoài
 */
public record HeartbeatCommand(
        String userId,
        String activeProfileId,
        String status,
        String trackingSessionId,
        String ipAddress,
        String userAgent) {
}
