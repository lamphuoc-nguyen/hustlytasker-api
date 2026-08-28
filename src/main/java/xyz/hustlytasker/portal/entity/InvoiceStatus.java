package xyz.hustlytasker.portal.entity;

/**
 * Enum native Postgres {@code InvoiceStatus} ({@code V1__baseline.sql:110}).
 *
 * <p>{@link #VOID} là giá trị msg#50 dùng để quyết định đường phục vụ PDF: hoá đơn có {@code filePath}
 * <b>và</b> không VOID thì redirect thẳng file đã lưu; ngược lại render lại. Lưu ý VOID <b>không</b> bị
 * 404 — xem §3 cụm 5 của checklist F09.
 */
public enum InvoiceStatus {
    DRAFT,
    SENT,
    PAID,
    OVERDUE,
    VOID
}
