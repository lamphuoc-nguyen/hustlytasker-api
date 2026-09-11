package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/** RV G7 — {@code POST /api/v1/review/items/group}: 2–200 asset cùng một thư mục ⇒ thư mục mới chứa chúng. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GroupReviewItemsRequest {

    @NotBlank(message = "workspaceId không được để trống")
    private String workspaceId;

    @NotNull(message = "assetIds không được để trống")
    @Size(min = 2, max = 200, message = "Chọn từ 2 đến 200 tệp")
    private List<@NotBlank String> assetIds;

    private String name;
}
