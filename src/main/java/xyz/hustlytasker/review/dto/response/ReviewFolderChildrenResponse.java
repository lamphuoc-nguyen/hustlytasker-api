package xyz.hustlytasker.review.dto.response;

import lombok.Builder;

import java.util.List;

/**
 * RV G4 — {@code GET /api/v1/review/folders/{id}/children}. {@code folders} chỉ có ở trang đầu (không cursor); {@code assets}
 * phân trang keyset, {@code nextCursor} null = hết. {@code summary} mô tả cả thư mục chứa, không riêng trang này:
 * {@code totalBytes} là byte sống của cả cây con.
 */
@Builder
public record ReviewFolderChildrenResponse(
        List<ReviewFolderResponse> folders,
        List<ReviewExplorerAssetResponse> assets,
        Summary summary,
        String nextCursor
) {

    @Builder
    public record Summary(long folderCount, long assetCount, long totalBytes) {
    }
}
