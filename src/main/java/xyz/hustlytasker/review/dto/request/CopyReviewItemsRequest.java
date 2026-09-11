package xyz.hustlytasker.review.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * RV H6 — {@code POST /api/v1/review/items/copy}. Khuôn {@link MoveReviewItemsRequest} (workspace trong body, đối chiếu số lượng
 * ⇒ IDOR-generic, trần 200 mục chọn) nhưng không {@code expectedRowVersion}: copy không ghi lên nguồn. {@code targetFolderId}
 * vắng = gốc. {@code type} chỉ {@code FOLDER}/{@code ASSET}; {@code VERSION} ⇒ {@code 1314}.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CopyReviewItemsRequest {

    @NotBlank(message = "workspaceId không được để trống")
    private String workspaceId;

    private String targetFolderId;

    @NotEmpty(message = "items không được để trống")
    @Size(max = 200, message = "Mỗi lượt sao chép tối đa 200 mục")
    private List<@Valid Item> items;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Item {

        @NotNull(message = "type không được để trống")
        private ReviewTrashItemType type;

        @NotBlank(message = "id không được để trống")
        private String id;
    }
}
