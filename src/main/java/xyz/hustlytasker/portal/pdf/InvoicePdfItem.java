package xyz.hustlytasker.portal.pdf;

import lombok.Builder;

import java.math.BigDecimal;

/**
 * Một dòng hoá đơn — đối chiếu 1:1 với cột DESCRIPTION / QTY / RATE / AMOUNT của tờ hoá đơn thật.
 *
 * <p>Mirror của {@code PortalSnapshotResponse.PortalInvoiceItem} (F09), tách riêng cho
 * {@code NamedInterface("pdf")} vì DTO JSON của portal không nằm trong ranh giới module cần mở cho
 * {@code finance} — xem {@code package-info.java}. {@code taskId} cố ý KHÔNG có mặt, cùng lý do bản gốc.
 *
 * <p>Invoice editor (V99): {@link #discountPercent} — a per-line discount, printed as a DISC. column only when some line of
 * the sheet has one; {@link #groupLabel} — the group the line prints under. Both null on every line issued before.
 */
@Builder
public record InvoicePdfItem(
        String description,
        Integer quantity,
        /** Cột RATE trên hoá đơn. */
        BigDecimal unitPrice,
        /** Cột AMOUNT trên hoá đơn (already net of the line discount). */
        BigDecimal amount,
        /** Per-line discount in percent; null = none. */
        BigDecimal discountPercent,
        /** The heading of the group the line prints under (a header row before each run of the same label); null = none. */
        String groupLabel
) {
}
