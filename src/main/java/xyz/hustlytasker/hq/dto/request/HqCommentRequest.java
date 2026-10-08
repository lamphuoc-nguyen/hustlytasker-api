package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record HqCommentRequest(
        @NotBlank(message = "Bình luận không được để trống")
        @Size(max = 5000, message = "Bình luận tối đa 5000 ký tự")
        String body
) {
}
