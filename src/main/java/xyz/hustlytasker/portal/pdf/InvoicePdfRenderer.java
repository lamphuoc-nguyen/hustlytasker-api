package xyz.hustlytasker.portal.pdf;

/**
 * F09 cụm 5, msg#52 — dựng lại tờ PDF hoá đơn từ dữ liệu. F14 msg#31-40 (module {@code finance}) tái sử
 * dụng đúng interface này thay vì dựng một bản OpenPDF layout thứ hai — xem {@code package-info.java}.
 *
 * <p><b>Nguồn duy nhất là ảnh chụp lúc phát hành</b> ({@code billingSnapshot} + các dòng
 * {@code InvoiceItem}), không phải join sống sang {@code BillingProfile}. Đó là quyết định A6, và nó là
 * lý do một hoá đơn cũ in ra số tài khoản của thời điểm đó chứ không phải hôm nay. (Điều này áp dụng cho
 * đường {@code portal}; đường {@code finance.generateInvoicePDF} không đọc {@code Invoice} nào — msg#31
 * nhận thẳng một pdfPayload từ request, xem {@code InvoicePdfData}.)
 */
public interface InvoicePdfRenderer {

    /**
     * @param invoice dữ liệu ĐÃ qua kiểm phạm vi — renderer không tự gác cửa.
     * @return bytes của một file PDF hoàn chỉnh.
     */
    byte[] render(InvoicePdfData invoice);
}
