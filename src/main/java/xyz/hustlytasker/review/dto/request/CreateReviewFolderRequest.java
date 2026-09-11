package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * RV G3 — {@code POST /api/v1/review/folders}. {@code parentId} vắng = gốc của workspace. {@code name} không gắn
 * {@code @NotBlank}: service trim rồi kiểm 1–255 / không "/" và trả đúng một mã {@code 1315} cho mọi dạng tên hỏng.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateReviewFolderRequest {

    @NotBlank(message = "workspaceId không được để trống")
    private String workspaceId;

    private String parentId;

    private String name;
}
