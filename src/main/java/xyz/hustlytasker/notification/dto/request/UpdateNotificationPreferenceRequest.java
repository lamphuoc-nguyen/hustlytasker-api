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
 * bật/tắt email trên UI không được vô tình xoá giờ im lặng đã đặt từ trước. Ngoại lệ duy nhất là muốn XOÁ giờ
 * im lặng: việc đó cần một tín hiệu tường minh chứ không thể diễn đạt bằng null ở đây, và diagram không vẽ
 * nhánh nào cho nó — để lại cho Giai đoạn C quyết định (một giá trị quy ước, hay một endpoint riêng), chứ
 * không tự chọn ở tầng DTO.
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
}
