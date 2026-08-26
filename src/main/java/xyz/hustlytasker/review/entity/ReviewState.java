package xyz.hustlytasker.review.entity;

// Enum native Postgres "ReviewState" (V1__baseline.sql:201). F06 chỉ ghi 2 giá trị đầu:
// DRAFT lúc tạo version, AWAITING_REVIEW khi version sang READY.
// CHANGES_REQUESTED/APPROVED thuộc F07 (Team review + status) và F08 (Guest /r/ decision).
public enum ReviewState {
    DRAFT,
    AWAITING_REVIEW,
    CHANGES_REQUESTED,
    APPROVED
}
