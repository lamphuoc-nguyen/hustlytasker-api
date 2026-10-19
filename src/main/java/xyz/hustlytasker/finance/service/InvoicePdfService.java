package xyz.hustlytasker.finance.service;

import xyz.hustlytasker.finance.dto.request.GenerateInvoicePdfRequest;

/** F14 msg#31-40 — cụm 3, render PDF từ một payload gửi thẳng lên (§0/§3, không đọc {@code Invoice}). */
public interface InvoicePdfService {

    byte[] generateInvoicePDF(String callerUserId, GenerateInvoicePdfRequest request);

    /**
     * Invoice editor (V99) — renders the editor's PDF preview built (after its access checks) by
     * {@code InvoiceService.previewPdfData}. Only data that method returned may be passed here.
     */
    byte[] renderPreview(xyz.hustlytasker.portal.pdf.InvoicePdfData previewData);
}
