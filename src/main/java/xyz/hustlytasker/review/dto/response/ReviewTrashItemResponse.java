package xyz.hustlytasker.review.dto.response;

import lombok.Builder;
import xyz.hustlytasker.review.dto.request.ReviewTrashItemType;

import java.time.LocalDateTime;

/**
 * P6 Giai đoạn E — một dòng của {@code listTrash}. Danh sách PHẲNG, các loại trộn chung, đúng như màn
 * "Recently Deleted" của {@code TeamTrash} mà class diagram vẽ.
 *
 * <p>{@code parentId} mang nghĩa khác nhau theo {@link #type}: với FOLDER là {@code ReviewFolder.parentId}
 * (có thể {@code null} — folder gốc), với ASSET là {@code ReviewAsset.folderId} (không bao giờ null), với VERSION (RV H4) là
 * {@code assetId}. Gộp vào một trường vì client dùng nó cho đúng một việc: biết mục này vốn nằm ở đâu.
 *
 * <p>{@code parentAlive} nói **cha của mục này còn sống hay không** — chính là điều kiện mà Giai đoạn F
 * dùng để quyết định re-home về root ({@code movedToRoot} của msg#21). Trả sẵn ở đây để UI cảnh báo được
 * TRƯỚC khi người dùng bấm Khôi phục, thay vì báo sau. VERSION chỉ được liệt kê khi asset còn sống nên luôn {@code true}.
 *
 * <p><b>Không có trường kích thước.</b> Diagram không vẽ nó, và hai nguồn khả dĩ đều sai theo cách riêng:
 * {@code ReviewFolder.totalSizeBytes} là counter của các mục CÒN SỐNG (một folder trong thùng rác luôn về
 * 0, xem {@code ReviewTrashServiceImpl.decrementFolderCounters}), còn tổng {@code sizeBytes} của asset thì
 * cần thêm một câu query cho mỗi trang. {@code bytesFreed} là con số của nhánh purge (msg#35), thuộc Giai
 * đoạn G — đã bị loại.
 *
 * @param name          FOLDER/ASSET: tên mục; VERSION: {@code fileName} của version
 * @param path          FOLDER: path của nó; ASSET/VERSION: path thư mục chứa asset
 * @param assetId       RV H4 — chỉ VERSION
 * @param versionNumber RV H4 — chỉ VERSION
 */
@Builder
public record ReviewTrashItemResponse(
        ReviewTrashItemType type,
        String id,
        String name,
        String parentId,
        boolean parentAlive,
        String path,
        LocalDateTime deletedAt,
        String deletedById,
        String deleteBatchId,
        String assetId,
        Integer versionNumber
) {
}
