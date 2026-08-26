package xyz.hustlytasker.review.entity;

// Enum native Postgres "ReviewMediaKind" (V1__baseline.sql:178) — map bằng @JdbcTypeCode(NAMED_ENUM),
// đúng khuôn ProfileAccess.role/Notification.type. KHÔNG thêm giá trị ở đây mà không có migration
// ALTER TYPE tương ứng (bài học F05 V5).
public enum ReviewMediaKind {
    IMAGE,
    VIDEO
}
