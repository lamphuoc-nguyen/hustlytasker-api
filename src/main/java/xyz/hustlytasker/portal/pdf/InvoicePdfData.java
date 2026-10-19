package xyz.hustlytasker.portal.pdf;

import lombok.Builder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Input contract của {@link InvoicePdfRenderer} — CHỈ các trường renderer thật sự đọc (xác nhận bằng cách
 * đọc toàn bộ {@code OpenPdfInvoiceRenderer}), không bao giờ chạm {@code id/downloadable/workspaceId/clientId}.
 *
 * <p>Đây KHÔNG phải {@code PortalSnapshotResponse.PortalInvoice} (DTO JSON của portal) — hai
 * caller của renderer có hai nguồn dữ liệu khác nhau: một hoá đơn ĐÃ LƯU (cổng khách, và đường admin khi số hoá đơn gửi lên
 * là một hoá đơn đã lưu của workspace đó) dựng qua {@link IssuedInvoicePdf#of}; đường admin với một số hoá đơn chưa lưu
 * (bản nháp) dựng thẳng từ pdfPayload. Gộp chung một kiểu sẽ buộc {@code finance} phải biết về
 * {@code downloadable}/`workspaceId` JSON-only fields nó không có nghĩa gì.
 *
 * <p>Invoice editor (2026-10-17, V99): the fields of the edited sheet. Every one is nullable and renders its pre-V99 default
 * when null, so a hand-built {@code InvoicePdfData} (tests, the payload route) prints exactly as before.
 */
@Builder
public record InvoicePdfData(
        /**
         * Agency phát hành, in ở đầu tờ. Hoá đơn đã lưu: lấy từ ảnh chụp lúc phát hành ({@code billingSnapshot.issuerName},
         * QA R3 VQ-07) — không bao giờ từ hồ sơ agency đang sống. {@code null} ⇒ renderer dùng tên người thụ hưởng.
         */
        String issuerName,
        String invoiceNumber,
        LocalDateTime issueDate,
        LocalDateTime dueDate,
        /** Subtotal đã chốt — KHÔNG tự cộng lại từ items (xem {@code OpenPdfInvoiceRenderer.totals}). */
        BigDecimal subtotal,
        BigDecimal totalDue,
        String currency,
        PortalBillingInfo billing,
        List<InvoicePdfItem> items,
        /**
         * QA R3 VQ-07 — the invoice is VOID: the sheet says VOID (title + watermark), shows no amount due ("Voided — nothing
         * is due") and no payment instructions. False for every invoice that is not stored as VOID.
         */
        boolean voided,
        // ---- Invoice editor (V99) ----
        /** The heading; null = "INVOICE". */
        String title,
        /** The issuer's address and email lines under its name; null = none. */
        String issuerAddress,
        String issuerEmail,
        /** The BILL TO block; null = the label alone (pre-V99). */
        IssuedClientSnapshot billTo,
        /** The label next to the due date; null = "DUE DATE". */
        String dueDateLabel,
        /** The client's PO / reference; null = no line. */
        String poReference,
        /** The invoice-level discount: percent when entered as one (printed in the label), amount applied (0/null = no row). */
        BigDecimal discountPercent,
        BigDecimal discountAmount,
        /** Tax in percent and amount; 0/null = no row (A13: a sheet without tax prints no tax line). */
        BigDecimal taxPercent,
        BigDecimal taxAmount,
        /** The deposit actually taken; null = infer it from {@code subtotal − totalDue} as before V99. */
        BigDecimal depositApplied,
        String notes,
        String terms,
        /** An http(s) link printed with the payment information; null = none. */
        String paymentLink,
        /**
         * V99 — the editor's PDF preview of a sheet NOT issued yet: a grey "PREVIEW" stamp across every page (a VOID invoice
         * keeps its VOID stamp). False for every stored invoice.
         */
        boolean preview
) {
}
