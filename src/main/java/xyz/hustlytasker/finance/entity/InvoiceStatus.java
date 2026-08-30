package xyz.hustlytasker.finance.entity;

/**
 * Enum native Postgres {@code InvoiceStatus} ({@code V1__baseline.sql:110}). Dời từ
 * {@code portal.entity.InvoiceStatus} sang đây cùng {@link Invoice} (F14 D1, 2026-08-30) — {@code portal}
 * giờ đọc qua {@code xyz.hustlytasker.portal.invoice.InvoicePortalQuery}, không còn thấy enum này trực
 * tiếp (view trả về {@code status} dạng {@code String}, xem javadoc interface đó).
 *
 * <p>{@link #VOID} là giá trị F09 msg#50 dùng để quyết định đường phục vụ PDF: hoá đơn có {@code filePath}
 * <b>và</b> không VOID thì redirect thẳng file đã lưu; ngược lại render lại. Lưu ý VOID <b>không</b> bị
 * 404 — xem §3 cụm 5 của checklist F09.
 *
 * <p><b>F14 D4</b> — {@link #DRAFT} và {@link #OVERDUE} là dead state: {@code createInvoiceRecord} luôn ghi
 * {@link #SENT}, không code path nào từng ghi {@code DRAFT} (chỉ là default schema) hay chuyển sang
 * {@code OVERDUE}. Giữ nguyên trong enum vì baseline DDL đã định nghĩa, không phải bằng chứng có writer.
 */
public enum InvoiceStatus {
    DRAFT,
    SENT,
    PAID,
    OVERDUE,
    VOID
}
