package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.response.ShareLinkResponse;
import xyz.hustlytasker.review.entity.ShareLink;

/** F07 C2 — "SharesService" (SH) của sequence diagram, message #27-29 — và RV C5 "Copy link khách". */
public interface SharesService {

    /**
     * Lấy hoặc tạo link {@code /r/[slug]} "chính" (tên {@code CLIENT_BOARD}) của task chứa
     * {@code assetId}, và đảm bảo asset đó có trong board của link — idempotent, an toàn dưới đua
     * (advisory lock cho phần get-or-create-link, UNIQUE constraint cho phần thêm item).
     */
    ShareLink getOrCreatePrimaryShareForAsset(String workspaceId, String taskId, String assetId, String actorUserId);

    /**
     * RV C5 — {@code POST /api/v1/review/assets/{assetId}/share} ("Copy link khách" của class diagram F07): link
     * {@code CLIENT_BOARD} của task chứa asset — CÙNG link mà approve-send gửi khách — tạo nếu chưa có. Guard giống
     * approve-send/confirm-fix trừ quyền: mọi thành viên workspace (quyền review của Java là cấp workspace).
     */
    ShareLinkResponse getOrCreateClientBoardForAsset(String callerUserId, String assetId);
}
