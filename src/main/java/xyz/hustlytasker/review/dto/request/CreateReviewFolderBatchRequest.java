package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * RV H2 — {@code POST /api/v1/review/folders/batch}: dựng cây thư mục khi người dùng kéo thả cả một thư mục vào trình duyệt.
 * {@code parentId} vắng = gốc của workspace. Mỗi phần tử {@code paths} là đường dẫn tương đối kiểu {@code "a/b/c"}; service
 * tự thêm mọi tiền tố. Không {@code @Size}: quá 250 đường dẫn trả đúng mã {@code 1329}, không phải lỗi validation chung.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateReviewFolderBatchRequest {

    @NotBlank(message = "workspaceId không được để trống")
    private String workspaceId;

    private String parentId;

    @NotEmpty(message = "paths không được để trống")
    private List<String> paths;
}
