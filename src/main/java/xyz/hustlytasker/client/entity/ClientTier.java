package xyz.hustlytasker.client.entity;

/**
 * Enum native Postgres {@code ClientTier} ({@code V1__baseline.sql:530}), map bằng
 * {@code @JdbcTypeCode(NAMED_ENUM)} — đúng khuôn {@code ReviewMediaKind}/{@code ProfileAccess.role}/
 * {@code Notification.type}.
 *
 * <p>F15 Giai đoạn B (2026-09-01): checklist ban đầu khuyến nghị map {@code tier} thành {@code String}
 * thay vì enum Java, đúng lý do nêu ở {@link Client#getTier() javadoc field} — nhưng chạy thật cho thấy
 * {@code @JdbcTypeCode(SqlTypes.NAMED_ENUM)} trên một field {@code String} làm Hibernate ném
 * {@code NullPointerException} lúc build metadata ({@code PostgreSQLEnumJdbcType.addAuxiliaryDatabaseObjects}
 * gọi {@code EnumHelper.getEnumeratedValues} — hàm này đòi kiểu Java phải THẬT SỰ là enum để gọi
 * {@code values()}, String không có gì để gọi). Đây là giới hạn thật của cơ chế NAMED_ENUM trong Hibernate
 * 6, không phải lỗi cấu hình — nên quay lại enum Java, cùng khuôn 8+ cột enum native khác của cả dự án,
 * thay vì cố mở một đường ánh xạ String chưa từng có tiền lệ nào chạy được.
 *
 * <p>Hằng số {@link #standard} viết thường CÓ CHỦ Ý — đúng giá trị thật trong DB
 * ({@code DEFAULT 'standard'::"ClientTier"}, ba chữ hoa còn lại {@code DIAMOND}/{@code GOLD}/
 * {@code SILVER}/{@code WARNING}). {@code NAMED_ENUM} ghi/đọc bằng {@code Enum.name()} nguyên văn — đặt
 * tên khác đi (vd {@code STANDARD}) sẽ ném lỗi Postgres {@code invalid input value for enum ClientTier}
 * ngay khi ghi. KHÔNG thêm giá trị ở đây mà không có migration {@code ALTER TYPE} tương ứng (bài học F05 V5).
 */
public enum ClientTier {
    DIAMOND,
    GOLD,
    SILVER,
    WARNING,
    standard
}
