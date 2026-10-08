package xyz.hustlytasker.review.dto.response;

import lombok.Builder;
import xyz.hustlytasker.review.dto.request.ReviewTrashItemType;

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
 *
 * <p><b>{@code skipped} — OC C8 (Q-OC-12 = Q6 = (b), 2026-09-21).</b> Mục không về được vì va tên, ở lại thùng rác. Cùng
 * khuôn {@code RestoreClientResponse.skipped} của lane Client (P6 B2c): {@code reason} là mã máy đọc, FE tự chọn câu hiển thị.
 * Luôn có mặt (rỗng khi không bỏ gì).
 */
@Builder
public record RestoreReviewItemsResponse(
        List<ReviewItemRef> restored,
        List<ReviewItemRef> movedToRoot,
        int versions,
        List<SkippedItem> skipped
) {

    public record SkippedItem(ReviewTrashItemType type, String id, String name, SkipReason reason) {
    }

    public enum SkipReason {
        /** Tên (không phân biệt hoa thường) đang bị một mục SỐNG cùng cha chiếm. */
        DUPLICATE_NAME_WITH_LIVE,
        /** Trùng tên với một mục KHÁC cùng về một cha trong chính lượt này — không chọn hộ bên thắng, cả hai ở lại. */
        DUPLICATE_NAME_WITHIN_RESTORE,
        /** Bản thân không va chạm, nhưng thư mục cha của nó ở lại thùng rác nên nó không có chỗ để về. */
        PARENT_SKIPPED
    }
}
