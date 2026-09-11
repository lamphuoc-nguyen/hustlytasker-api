package xyz.hustlytasker.review.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * RV G8 — {@code POST /api/v1/review/items/move}. {@code workspaceId} trong body như {@code DeleteReviewItemsRequest} (guard
 * nhận workspace tường minh, đối chiếu số lượng item ⇒ IDOR-generic). {@code targetFolderId} vắng = gốc. Trần 200 cùng lý do
 * thùng rác: mỗi thư mục kéo theo một BFS cây con trong cùng transaction đang giữ khoá cây.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MoveReviewItemsRequest {

    @NotBlank(message = "workspaceId không được để trống")
    private String workspaceId;

    private String targetFolderId;

    @NotEmpty(message = "items không được để trống")
    @Size(max = 200, message = "Mỗi lượt di chuyển tối đa 200 mục")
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

        @PositiveOrZero(message = "expectedRowVersion không được âm")
        private Integer expectedRowVersion;
    }
}
