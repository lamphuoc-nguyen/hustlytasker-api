package xyz.hustlytasker.portal.pdf;

import lombok.Builder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Input contract của {@link InvoicePdfRenderer} — CHỈ các trường renderer thật sự đọc (xác nhận bằng cách
 * đọc toàn bộ {@code OpenPdfInvoiceRenderer}: {@code issuerName/invoiceNumber/issueDate/dueDate/subtotal/totalDue/
 * currency/billing/items/voided}, không bao giờ chạm {@code id/downloadable/workspaceId/clientId}).
 *
 * <p>Đây KHÔNG phải {@code PortalSnapshotResponse.PortalInvoice} (DTO JSON 12 trường của portal) — hai
 * caller của renderer có hai nguồn dữ liệu khác nhau: một hoá đơn ĐÃ LƯU (cổng khách, và đường admin khi số hoá đơn gửi lên
 * là một hoá đơn đã lưu của workspace đó) dựng qua {@link IssuedInvoicePdf#of}; đường admin với một số hoá đơn chưa lưu
 * (bản nháp) dựng thẳng từ pdfPayload. Gộp chung một kiểu 12 trường sẽ buộc {@code finance} phải biết về
 * {@code downloadable}/`workspaceId` JSON-only fields nó không có nghĩa gì.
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
        boolean voided
) {
}
