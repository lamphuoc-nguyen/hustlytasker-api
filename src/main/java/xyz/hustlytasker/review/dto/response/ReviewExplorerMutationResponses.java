package xyz.hustlytasker.review.dto.response;

import lombok.Builder;
import xyz.hustlytasker.review.dto.request.ReviewTrashItemType;

import java.util.List;

/** RV G7/G8 — ba response nhỏ của các đường ghi cây, gom một file vì không cái nào có logic riêng. */
public final class ReviewExplorerMutationResponses {

    private ReviewExplorerMutationResponses() {
    }

    /**
     * G8. Mọi item của request đều có mặt: item đã ở đích hoặc nằm trong một thư mục cũng được chọn giữ nguyên
     * {@code rowVersion}; item thật sự dời mang {@code rowVersion} mới.
     */
    @Builder
    public record Move(List<Moved> moved) {
    }

    @Builder
    public record Moved(ReviewTrashItemType type, String id, int rowVersion) {
    }

    /** G7 group. */
    @Builder
    public record Group(String folderId, ReviewFolderResponse folder) {
    }

    /** G7 ungroup — {@code movedAssetIds} là asset SỐNG đã về cha (asset trong thùng rác cũng về cha nhưng không liệt kê). */
    @Builder
    public record Ungroup(List<String> movedAssetIds, String parentId) {
    }
}
