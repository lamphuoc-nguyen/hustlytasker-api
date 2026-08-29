package xyz.hustlytasker.portal.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** F11 {@code editTaskComment(commentId, workspaceId, body)}. {@code visibility} bất biến sau khi tạo
 * (xem state diagram §4), nên không có trường đó ở đây — chỉ {@code body} đổi được. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EditTaskCommentRequest {

    @NotBlank(message = "Nội dung bình luận không được để trống")
    @Size(max = 10000, message = "Nội dung quá dài")
    private String body;
}
