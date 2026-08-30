package xyz.hustlytasker.notification.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.notification.entity.EmailDigestMode;

/**
 * F12 msg#43-47 {@code updateMyNotificationPreferences(params)}.
 *
 * <p><b>Mọi field đều nullable, và null nghĩa là "giữ nguyên", không phải "xoá".</b> Đây là ngữ nghĩa PATCH —
 * bật/tắt email trên UI không được vô tình xoá giờ im lặng đã đặt từ trước.
 *
 * <p><b>Giai đoạn C đã trả lời câu hỏi mà Giai đoạn B để mở ở đây: {@link #clearQuietHours}.</b> Muốn XOÁ giờ
 * im lặng thì cần một tín hiệu tường minh — {@code null} đã có nghĩa "giữ nguyên" nên không thể mang thêm
 * nghĩa "xoá", và một giá trị quy ước kiểu {@code -1} sẽ vừa phá {@code @Min(0)} vừa bắt client nhớ một luật
 * không viết ở đâu cả. Một cờ boolean riêng đọc ra ngay được ý định. Endpoint riêng cũng đã cân nhắc và bỏ:
 * nó thêm một path vào bảng rule × path của Giai đoạn D để diễn đạt một thao tác con của chính PATCH này.
 *
 * <p>Gửi {@code clearQuietHours = true} CÙNG LÚC với {@code quietHoursStart}/{@code quietHoursEnd} khác null
 * là mâu thuẫn, và bị từ chối bằng {@code NOTIFICATION_QUIET_HOURS_CONFLICT} (1196) chứ không im lặng chọn
 * một vế — ràng buộc chéo giữa ba field là thứ {@code @Min}/{@code @Max} không diễn đạt được, nên nó phải
 * sống ở tầng service.
 *
 * <p><b>{@code quietHoursStart > quietHoursEnd} là HỢP LỆ</b> — đó là khoảng vắt qua nửa đêm (22→7). Không có
 * ràng buộc chéo nào ở đây, và diagram cũng không vẽ ràng buộc "phải có cả hai hoặc không có cái nào"; đừng
 * thêm luật mà nguồn sự thật không có.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateNotificationPreferenceRequest {

    private Boolean emailEnabled;

    /**
     * msg#43 — nhánh {@code alt} "digest mode không hợp lệ". Chặn ngay ở tầng bean validation thay vì để
     * service ném {@code AppException}: bốn giá trị này là hằng số của giao thức, không phải một trạng thái
     * cần tra DB mới biết. Regex lấy từ {@link EmailDigestMode#PATTERN} để không có bản sao thứ hai của danh
     * sách trôi lệch với {@link EmailDigestMode#VALID}.
     */
    @Pattern(regexp = EmailDigestMode.PATTERN,
            message = "Chế độ gửi email phải là REALTIME, HOURLY, DAILY hoặc OFF")
    private String emailDigestMode;

    /** msg#44 — giờ trong ngày, 0-23. */
    @Min(value = 0, message = "Giờ bắt đầu im lặng phải trong khoảng 0-23")
    @Max(value = 23, message = "Giờ bắt đầu im lặng phải trong khoảng 0-23")
    private Integer quietHoursStart;

    /** msg#44 — giờ trong ngày, 0-23. */
    @Min(value = 0, message = "Giờ kết thúc im lặng phải trong khoảng 0-23")
    @Max(value = 23, message = "Giờ kết thúc im lặng phải trong khoảng 0-23")
    private Integer quietHoursEnd;

    /**
     * F12 Giai đoạn C — đặt {@code true} để XOÁ giờ im lặng (cả hai cột về {@code null}). Xem javadoc class:
     * đây là tín hiệu tường minh thay cho một giá trị quy ước, và nó loại trừ hai field ngay bên trên.
     *
     * <p>{@code null}/{@code false} đều nghĩa là "không xoá" — cờ này không bao giờ tự BẬT lại giờ im lặng.
     */
    private Boolean clearQuietHours;
}
