package xyz.hustlytasker.review.dto.response;

import lombok.Builder;
import xyz.hustlytasker.review.dto.request.ReviewTrashItemType;

import java.util.List;
import java.util.Map;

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

    /**
     * H2 folders/batch. {@code map}: mỗi cách viết đường dẫn client gửi (từng segment đã trim, bỏ segment rỗng, nối "/") và
     * mọi tiền tố của nó → {@code folderId}. Hai cách viết khác hoa thường cùng trỏ một thư mục. {@code created} = số thư mục
     * thật sự tạo mới (phần còn lại là dùng lại).
     */
    @Builder
    public record FolderBatch(String parentId, Map<String, String> map, int created) {
    }

    /** H5 tách — asset mới chứa version vừa tách, và asset nguồn sau khi head được trỏ lại. */
    @Builder
    public record Detach(ReviewExplorerAssetResponse asset, ReviewExplorerAssetResponse sourceAsset) {
    }

    /** H5 gộp — asset đích sau khi gộp, và id mọi version đã dời sang (kể cả trong thùng rác) theo số mới tăng dần. */
    @Builder
    public record Stack(ReviewExplorerAssetResponse asset, List<String> mergedVersionIds) {
    }

    /**
     * H6 copy — mọi thư mục/asset đã tạo (cha trước con), và asset bị bỏ vì head không READY / không có bản gốc R2 (asset đó không
     * có gì để dùng chung — up lại mới có).
     */
    @Builder
    public record Copy(List<Copied> copied, List<String> skippedAssetIds) {
    }

    @Builder
    public record Copied(ReviewTrashItemType type, String sourceId, String newId) {
    }
}
