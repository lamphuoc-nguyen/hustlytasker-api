package xyz.hustlytasker.review.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Body của {@code POST /api/v1/review/share/{slug}/comments} — F08 C1, sequence msg#18-26.
 *
 * <p>Khác {@link CreateCommentRequest} (đường nhân viên) ở đúng ba điểm: có {@code versionId} trong
 * body (khách không đi qua URL theo versionId, họ đang ở trang của một link chia sẻ), có cặp
 * {@code guestName}/{@code guestEmail} tuỳ chọn cho nhánh danh tính inline (xem
 * {@link GuestIdentityFields}), và không có gì khác — mọi trường comment còn lại giống hệt.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateGuestCommentRequest implements GuestIdentityFields {

    @NotBlank(message = "Thiếu versionId")
    private String versionId;

    /** RV E2: như nhân viên (msg#11) — cần một trong body / annotation / attachments, kiểm ở service (1294). */
    @Size(max = 5000, message = "Nội dung comment tối đa 5000 ký tự")
    private String body;

    /** Điểm neo trên timeline (ms). Null = comment chung, không gắn thời điểm nào. */
    private Integer timecodeMs;

    /** Chỉ hợp lệ khi có {@code timecodeMs} — {@code comment_range_needs_timecode}. */
    private Integer durationMs;

    /** Toạ độ vẽ tay trên khung hình tại {@code timecodeMs}. */
    private Object annotation;

    /** Reply cho một comment khác. Null = comment gốc. */
    private String parentId;

    private String guestName;

    @Email(message = "Email không hợp lệ")
    private String guestEmail;

    /** RV E2 — ảnh đã PUT qua {@code share/{slug}/comment-attachments/initiate} bằng CÙNG phiên khách. Tối đa 6. */
    @Size(max = 6, message = "Tối đa 6 ảnh đính kèm")
    private java.util.List<@Valid CommentAttachmentInput> attachments;
}
