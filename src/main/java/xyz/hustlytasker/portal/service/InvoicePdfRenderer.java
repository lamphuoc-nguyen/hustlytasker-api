package xyz.hustlytasker.portal.service;

import xyz.hustlytasker.portal.dto.response.PortalSnapshotResponse;

/**
 * F09 cụm 5, msg#52 — dựng lại tờ PDF hoá đơn từ dữ liệu.
 *
 * <p><b>Nguồn duy nhất là ảnh chụp lúc phát hành</b> ({@code billingSnapshot} + các dòng
 * {@code InvoiceItem}), không phải join sống sang {@code BillingProfile}. Đó là quyết định A6, và nó là
 * lý do một hoá đơn cũ in ra số tài khoản của thời điểm đó chứ không phải hôm nay.
 */
public interface InvoicePdfRenderer {

    /**
     * @param invoice hoá đơn ĐÃ qua kiểm phạm vi — renderer không tự gác cửa.
     * @return bytes của một file PDF hoàn chỉnh.
     */
    byte[] render(PortalSnapshotResponse.PortalInvoice invoice);
}
