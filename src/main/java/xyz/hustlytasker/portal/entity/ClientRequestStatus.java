package xyz.hustlytasker.portal.entity;

/**
 * Enum native Postgres {@code ClientRequestStatus} ({@code V1__baseline.sql:63}). Bốn giá trị, đúng thứ tự
 * khai báo trong DB.
 *
 * <p>F09 chỉ ghi {@link #NEW} (msg#40). Ba giá trị còn lại là vòng đời phía nhân viên, thuộc
 * <b>F10 · Client request inbox</b> — cùng khuôn {@code TaskStatusHistory.GUEST} mà F07 tạo sẵn và mãi tới
 * F08 mới có người ghi.
 */
public enum ClientRequestStatus {
    NEW,
    REVIEWING,
    ACCEPTED,
    REJECTED
}
