package xyz.hustlytasker.review.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * Body của {@code POST /api/v1/review/trash/restore} — msg#12 nguyên văn
 * ({@code POST /api/review/trash/restore items[]}).
 *
 * <p>⚠️ <b>Chọn MỘT mục sẽ khôi phục CẢ MẺ của nó.</b> Msg#20 viết rõ: <i>"tx clear deletedAt theo
 * deleteBatchId"</i> — theo mẻ, không theo id lẻ. Đây là hành vi người dùng nhìn thấy được và nó đến từ
 * diagram, không phải suy diễn: một lượt xoá là một đơn vị hoàn tác. {@code items[]} vì thế là "chỉ cho
 * tôi những mẻ nào", không phải "khôi phục đúng những dòng này".
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RestoreReviewItemsRequest {

    @NotBlank(message = "workspaceId không được để trống")
    private String workspaceId;

    @Valid
    @NotEmpty(message = "items không được để trống")
    @Size(max = 200, message = "Mỗi lượt khôi phục tối đa 200 mục")
    private List<ReviewTrashItemRef> items;
}
