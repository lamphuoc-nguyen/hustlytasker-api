package xyz.hustlytasker.review.dto.request;

/**
 * RV F2 — tham số {@code state} của {@code GET /api/v1/review/shares}. Trạng thái không lưu ở cột nào: tính từ
 * {@code revokedAt}/{@code expiresAt} ngay trong câu query, đúng cách {@code GuestShareGateServiceImpl.requireShare} tính —
 * một link hết hạn được gia hạn là LIVE trở lại ở cả hai phía mà không ai phải "mở lại".
 */
public enum ShareLinkStateFilter {
    ALL,
    /** Chưa thu hồi và chưa hết hạn — đúng tập link mà khách còn mở được. */
    LIVE,
    REVOKED,
    /** Chưa thu hồi nhưng {@code expiresAt} đã qua. */
    EXPIRED
}
