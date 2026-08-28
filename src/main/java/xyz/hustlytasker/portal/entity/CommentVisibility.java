package xyz.hustlytasker.portal.entity;

/**
 * Enum native Postgres {@code CommentVisibility} ({@code V1__baseline.sql:88}).
 *
 * <p>Mặc định của cột {@code TaskComment.visibility} là {@code CLIENT}, không phải {@code INTERNAL} —
 * ngược với {@code ReviewComment.isInternal} của F07 (mặc định {@code true}). Hai bảng comment khác nhau,
 * hai mặc định trái chiều: đọc nhầm là để lộ bình luận nội bộ ra portal.
 */
public enum CommentVisibility {
    INTERNAL,
    CLIENT
}
