package xyz.hustlytasker.portal.pdf;

import lombok.Builder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Input contract của {@link InvoicePdfRenderer} — CHỈ 7 trường renderer thật sự đọc (xác nhận bằng cách
 * đọc toàn bộ {@code OpenPdfInvoiceRenderer}: {@code invoiceNumber/issueDate/dueDate/subtotal/totalDue/
 * currency/billing/items}, không bao giờ chạm {@code id/status/downloadable/workspaceId/clientId}).
 *
 * <p>Đây KHÔNG phải {@code PortalSnapshotResponse.PortalInvoice} (DTO JSON 12 trường của portal) — hai
 * caller của renderer có hai nguồn dữ liệu khác nhau: {@code portal} dựng từ {@code Invoice} đã lưu
 * (qua {@code InvoicePortalQuery}), {@code finance.generateInvoicePDF} (msg#31) dựng thẳng từ một
 * pdfPayload admin gửi lên, không đọc {@code Invoice} nào cả. Gộp chung một kiểu 12 trường sẽ buộc
 * {@code finance} phải biết về {@code downloadable}/`workspaceId` JSON-only fields nó không có nghĩa gì.
 */
@Builder
public record InvoicePdfData(
        /**
         * OC F1 (BG6) — D-OC-4: agency phát hành ({@code Profile.name}), in ở đầu tờ. Cả hai nơi dựng tự tra từ workspace
         * của hoá đơn/request — không nhận từ payload. {@code null} ⇒ renderer dùng tên người thụ hưởng.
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
        List<InvoicePdfItem> items
) {
}
