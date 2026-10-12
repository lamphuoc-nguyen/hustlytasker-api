package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.request.CreateShareLinkRequest;
import xyz.hustlytasker.review.dto.request.ShareLinkStateFilter;
import xyz.hustlytasker.review.dto.request.UpdateShareLinkRequest;
import xyz.hustlytasker.review.dto.response.ShareLinkListResponse;
import xyz.hustlytasker.review.dto.response.ShareLinkResponse;

/**
 * F07 C2 — "SharesService" (SH) của sequence diagram, message #27-29 — RV C5 "Copy link khách" — và RV F: CRUD link
 * {@code /r/[slug]} cho nhân viên theo class diagram F07 {@code SharesService{createShareLink, setShareRevoked}}.
 *
 * <p><b>Quyền (Java-first, RV F):</b> tạo/đọc/sửa/thu hồi link nhân viên = ADMIN/OWNER (editor scope: link thuộc trang
 * Storage; spec v2 W1 fix: sửa/thu hồi không còn mở cho "người tạo" — xem {@code SharesServiceImpl.loadForWrite}). Link khách
 * của task: người gửi được (ReviewSendPolicy) lấy hoặc tạo; người khác chỉ XEM link khách đang sống có sẵn cut này. Đường ghi đòi workspace ACTIVE +
 * {@code assertWriteAllowed}; đường đọc chỉ cần là thành viên (như {@code listTrash}). Không có xoá cứng — {@code revokedAt} là
 * kill-switch (ERD), và xoá cứng chính là lỗi 500 §6 của hệ cũ ({@code Q-RV-18}).
 */
public interface SharesService {

    /**
     * RV C5 — {@code POST /api/v1/review/assets/{assetId}/share} ("Copy link khách" của class diagram F07): link
     * {@code CLIENT_BOARD} của task chứa asset — CÙNG link mà approve-send gửi khách.
     *
     * <p>Spec v2 R5 / §9.4 (W3-A): copying is READ-ONLY. It returns the task's live client link when the task is with the
     * client (A5/A6/A7, or Hoàn tất after it) and this cut is on that link; it never mints a link nor puts another cut on
     * one — Approve &amp; send ({@code ClientSendChain}) is the one way work reaches the client. Otherwise:
     * {@code REVIEW_CLIENT_LINK_SEND_FIRST} for someone who may send, {@code REVIEW_CLIENT_LINK_NOT_ALLOWED} for anyone else.
     * The method keeps its name for the controller and the billing rule × path tests.
     */
    ShareLinkResponse getOrCreateClientBoardForAsset(String callerUserId, String assetId);

    /**
     * RV F1 — {@code POST /api/v1/review/shares}: link do team tạo ({@code taskId} null theo ERD, slug UUID) chứa 1–20 asset
     * sống cùng workspace, tuỳ chọn mật khẩu (cổng {@code SHARE_LINK_PROTECTION}, trim 4–72) và hạn (phải ở tương lai).
     */
    ShareLinkResponse createShareLink(String callerUserId, CreateShareLinkRequest request);

    /**
     * RV F2 — {@code GET /api/v1/review/shares}: keyset {@code (createdAt DESC, id DESC)}; {@code limit} mặc định 50, kẹp
     * {@code [1,200]}; {@code assetId} null = không lọc.
     */
    ShareLinkListResponse listShareLinks(String callerUserId, String workspaceId, ShareLinkStateFilter state,
                                         String assetId, String cursor, int limit);

    /** RV F3 — {@code GET /api/v1/review/shares/{id}}: link + mục; không có / workspace khác / không phải thành viên ⇒ 1308. */
    ShareLinkResponse getShareLink(String callerUserId, String shareId);

    /**
     * RV F4 — {@code PATCH /api/v1/review/shares/{id}}: CAS {@code rowVersion} một câu UPDATE (1310); đặt/đổi/gỡ mật khẩu ⇒
     * xoá mọi {@code ShareLinkUnlock} của link ({@code RV-9}).
     */
    ShareLinkResponse updateShareLink(String callerUserId, String shareId, UpdateShareLinkRequest request);

    /**
     * RV F5 — {@code POST /api/v1/review/shares/{id}/revoke} (diagram {@code setShareRevoked(id, revoked)}): đã đúng trạng thái
     * ⇒ trả nguyên, không bump {@code rowVersion}.
     */
    ShareLinkResponse setShareRevoked(String callerUserId, String shareId, boolean revoked);
}
