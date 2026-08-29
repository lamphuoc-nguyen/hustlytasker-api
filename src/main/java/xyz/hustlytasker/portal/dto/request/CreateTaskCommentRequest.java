package xyz.hustlytasker.portal.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.portal.entity.CommentVisibility;

/**
 * F11 {@code createTaskComment(taskId, workspaceId, input)}. Body validate ở {@code @NotBlank} mức thô —
 * empty-after-sanitize (msg#16) vẫn phải kiểm lại ở service bằng {@code PortalTextSanitizer}, đúng khuôn
 * {@link PostTaskCommentRequest} của F09 (khoảng trắng thuần vẫn qua {@code @NotBlank} nhưng bị chặn sau
 * sanitize).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateTaskCommentRequest {

    @NotBlank(message = "Nội dung bình luận không được để trống")
    @Size(max = 10000, message = "Nội dung quá dài")
    private String body;

    /** Staff luôn phải chọn tường minh — không có mặc định ở DTO này (khác {@code TaskComment.visibility}
     * mặc định DB là CLIENT, vốn dành cho đường ghi của khách qua token). */
    @NotNull(message = "Vui lòng chọn phạm vi hiển thị của bình luận")
    private CommentVisibility visibility;

    /** Trả lời một bình luận khác. Null = bình luận gốc. */
    private String parentId;
}
