package xyz.hustlytasker.portal.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Body của {@code POST /api/v1/portal/share/{token}/tasks/{taskId}/request-changes} — F09 C3, msg#26-33.
 *
 * <p>{@code @NotBlank} chỉ chặn chuỗi rỗng THÔ ở tầng HTTP; msg#29's "rỗng sau sanitize" (khoảng trắng ẩn,
 * chỉ toàn ký tự điều khiển) là việc của {@code PortalTextSanitizer}, không phải annotation này.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RequestChangesRequest {

    @NotBlank(message = "Vui lòng mô tả cụ thể phần cần chỉnh sửa")
    @Size(max = 10000, message = "Nội dung quá dài")
    private String feedback;
}
