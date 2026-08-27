package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.entity.ShareLink;

/** F07 C2 — "SharesService" (SH) của sequence diagram, message #27-29. */
public interface SharesService {

    /**
     * Lấy hoặc tạo link {@code /r/[slug]} "chính" (tên {@code CLIENT_BOARD}) của task chứa
     * {@code assetId}, và đảm bảo asset đó có trong board của link — idempotent, an toàn dưới đua
     * (advisory lock cho phần get-or-create-link, UNIQUE constraint cho phần thêm item).
     */
    ShareLink getOrCreatePrimaryShareForAsset(String workspaceId, String taskId, String assetId, String actorUserId);
}
