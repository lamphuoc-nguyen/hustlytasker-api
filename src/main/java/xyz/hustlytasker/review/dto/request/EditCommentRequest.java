package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** RV D4 — body của {@code PATCH /api/v1/review/comments/{id}}: chỉ sửa được chữ, không sửa timecode/annotation/ảnh. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EditCommentRequest {

    @NotBlank(message = "Nội dung comment không được để trống")
    @Size(max = 5000, message = "Nội dung comment tối đa 5000 ký tự")
    private String body;
}
