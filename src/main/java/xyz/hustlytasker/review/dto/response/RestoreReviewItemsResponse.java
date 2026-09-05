package xyz.hustlytasker.review.dto.response;

import lombok.Builder;

import java.util.List;

/**
 * Msg#21 nguyên văn: {@code restored[] movedToRoot}.
 *
 * <p><b>{@code movedToRoot} là thông tin HÀNH VI, không được lược.</b> Người dùng bấm "Khôi phục" và
 * mong thứ đó quay lại đúng chỗ cũ; khi cha của nó vẫn còn trong thùng rác thì nó về root thay vào đó, và
 * nếu không nói ra thì người ta sẽ đi tìm ở chỗ cũ. Cùng lý lẽ mà {@code RestoreClientResponse.skipped}
 * của lane Client (P6 B2c) tồn tại.
 *
 * <p>{@code versions} là số {@code ReviewVersion} được khôi phục kèm theo. Chúng không nằm trong
 * {@code restored[]} vì không phải thứ người dùng chọn được ({@code ReviewTrashItemType}) — nhưng con số
 * thì có nghĩa, và nó là bằng chứng version đã thực sự ra khỏi tầm quét của sweep F16.
 */
@Builder
public record RestoreReviewItemsResponse(
        List<ReviewItemRef> restored,
        List<ReviewItemRef> movedToRoot,
        int versions
) {
}
