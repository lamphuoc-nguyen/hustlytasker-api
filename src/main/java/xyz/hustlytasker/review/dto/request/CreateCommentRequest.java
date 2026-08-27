package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Body của C1c ({@code POST /review/versions/{versionId}/comments}, sequence #8-9).
 *
 * <p>{@code durationMs} có mặt thì {@code timecodeMs} BẮT BUỘC có mặt — khớp constraint DB
 * {@code comment_range_needs_timecode}. Validate ở service (ErrorCode.BAD_REQUEST, msg#11) thay vì để
 * lọt xuống DB rồi bắt {@code DataIntegrityViolationException} — cùng nguyên tắc "tra trước, đừng để
 * va constraint" mọi nơi khác trong dự án đã áp dụng khi validate được rẻ ở tầng service.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateCommentRequest {

    @NotBlank(message = "Nội dung comment không được để trống")
    private String body;

    /** Điểm neo trên timeline (ms). Null = comment chung, không gắn thời điểm nào. */
    private Integer timecodeMs;

    /** Chỉ hợp lệ khi có {@code timecodeMs} — xem javadoc class. */
    private Integer durationMs;

    /** Toạ độ vẽ tay trên khung hình tại {@code timecodeMs}, tự do theo định dạng client vẽ ra. */
    private Object annotation;

    /** Reply cho một comment khác. Null = comment gốc. */
    private String parentId;
}
