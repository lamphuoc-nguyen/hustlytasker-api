package xyz.hustlytasker.notification.dto.response;

import lombok.Builder;

/**
 * F12 msg#69-70 — kết quả của GET xem trước link huỷ nhận email.
 *
 * <p><b>KHÔNG trả địa chỉ email, KHÔNG trả {@code userId}.</b> Endpoint này công khai và token nằm trong
 * một lá thư có thể bị chuyển tiếp; trả về địa chỉ biến nó thành cách xác nhận "token này thuộc về ai".
 * Trang xác nhận chỉ cần biết đúng hai điều: link còn dùng được không, và người này hiện đang bật hay
 * đã tắt email (để hiện "Huỷ nhận" hay "Bạn đã huỷ rồi").
 *
 * <p>Cùng kỷ luật {@code UnsubscribePreviewResponse} của F08 và {@code PortalUnsubscribePreviewResponse}
 * của F09 — ba đường huỷ đăng ký của ba loại người, cùng một mức lộ thông tin.
 */
@Builder
public record NotificationUnsubscribePreviewResponse(
        boolean emailEnabled
) {
}
