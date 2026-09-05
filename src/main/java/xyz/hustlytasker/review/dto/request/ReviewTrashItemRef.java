package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Một phần tử của {@code items[]} — đúng hai trường mà {@code deleteItems(items)} của class diagram cần
 * để biết phải tra bảng nào.
 *
 * <p>{@code id} là {@code text} tự do trong schema (không ràng buộc UUID), nên chỉ {@code @NotBlank} —
 * ràng thêm định dạng ở đây sẽ trả {@code 400} cho một id hợp lệ mà DB chấp nhận.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReviewTrashItemRef {

    @NotNull(message = "type không được để trống")
    private ReviewTrashItemType type;

    @NotBlank(message = "id không được để trống")
    private String id;
}
