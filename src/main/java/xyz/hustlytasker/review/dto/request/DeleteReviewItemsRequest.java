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
 * Body của {@code POST /api/v1/review/trash} ({@code deleteItems}).
 *
 * <p>{@code workspaceId} nằm trong body chứ không trên path — cùng khuôn {@code InitiateUploadRequest}
 * của F06, và cùng lý do: guard của module này (`ReviewAccessGuard`) nhận {@code workspaceId} tường minh
 * chứ không suy từ tài nguyên, nên nó phải đến từ request.
 *
 * <p><b>Trần 200 phần tử</b> là ràng buộc kỹ thuật, không phải quy tắc nghiệp vụ: mỗi phần tử FOLDER kéo
 * theo một lượt BFS cả subtree trong CÙNG một transaction, và một request không giới hạn có thể giữ khoá
 * ghi trên hàng nghìn dòng. Con số này không có trên diagram — nếu người dùng cần chọn nhiều hơn, đó là
 * một yêu cầu riêng, không phải thứ để nới âm thầm.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DeleteReviewItemsRequest {

    @NotBlank(message = "workspaceId không được để trống")
    private String workspaceId;

    @Valid
    @NotEmpty(message = "items không được để trống")
    @Size(max = 200, message = "Mỗi lượt xoá tối đa 200 mục")
    private List<ReviewTrashItemRef> items;
}
