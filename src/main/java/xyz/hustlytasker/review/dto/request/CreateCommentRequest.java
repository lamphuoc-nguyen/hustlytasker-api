package xyz.hustlytasker.review.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * Body của C1c ({@code POST /review/versions/{versionId}/comments}, sequence #8-9).
 *
 * <p><b>RV D3 (msg#11):</b> {@code body} KHÔNG còn bắt buộc — comment hợp lệ khi có ít nhất MỘT trong {@code body} /
 * {@code annotation} / {@code attachments}; thiếu cả ba ⇒ 1294. Kiểm ở service vì luật liên quan ba trường. Trước RV,
 * {@code @NotBlank body} chặn cả comment chỉ vẽ khoanh vùng (RV-14).
 *
 * <p>{@code durationMs} có mặt thì {@code timecodeMs} BẮT BUỘC có mặt — khớp constraint DB
 * {@code comment_range_needs_timecode}. Validate ở service (ErrorCode.BAD_REQUEST) thay vì để lọt xuống DB rồi bắt
 * {@code DataIntegrityViolationException} — cùng nguyên tắc "tra trước, đừng để va constraint" mọi nơi khác trong dự án.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateCommentRequest {

    @Size(max = 5000, message = "Nội dung comment tối đa 5000 ký tự")
    private String body;

    /** Điểm neo trên timeline (ms). Null = comment chung, không gắn thời điểm nào. */
    private Integer timecodeMs;

    /** Chỉ hợp lệ khi có {@code timecodeMs} — xem javadoc class. */
    private Integer durationMs;

    /** VX-E07 — the PDF page the comment is on (from 1). PDF versions only, and never with a timecode. */
    private Integer pageNumber;

    /** Toạ độ vẽ tay trên khung hình tại {@code timecodeMs}, tự do theo định dạng client vẽ ra. */
    private Object annotation;

    /** Reply cho một comment khác. Null = comment gốc. RV-4: cha phải sống, cùng version, là gốc. */
    private String parentId;

    /** RV D3 — ảnh đính kèm đã PUT lên R2 qua {@code initiate}. Tối đa 6. */
    @Size(max = 6, message = "Tối đa 6 ảnh đính kèm")
    private List<@Valid CommentAttachmentInput> attachments;
}
