package xyz.hustlytasker.portal.service;

import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;

/**
 * F09 cụm 5 (msg#45–55) — phục vụ file PDF hoá đơn cho khách.
 *
 * <p>F14 D1 (2026-08-30): {@code Invoice} thật đã dời sang module {@code finance} — mọi tham chiếu ở đây
 * đổi từ entity {@code portal.entity.Invoice} sang {@link InvoicePortalQuery.InvoiceView}, đọc qua cổng
 * {@link InvoicePortalQuery} mà {@code finance} implement. Hành vi không đổi, chỉ đổi kiểu dữ liệu.
 */
public interface PortalInvoiceService {

    /**
     * msg#49 — nạp hoá đơn NẰM TRONG phạm vi của token, hoặc ném {@code PORTAL_LINK_UNAVAILABLE}.
     *
     * <p><b>Cùng một mã 404 cho "không tồn tại" và "tồn tại nhưng của khách khác"</b>, y hệt luật msg#5
     * đã áp ở cổng. Tách ra sẽ biến endpoint thành máy dò: gõ thử id hoá đơn, mã khác nhau là biết id nào
     * có thật. Đây là bề mặt TÀI CHÍNH, nên hậu quả của một oracle ở đây nặng hơn ở cổng.
     *
     * <p><b>Phạm vi kiểm hai chiều</b> ({@code clientIds} + {@code workspaceIds}) — nguyên văn msg#49, và
     * PHẢI trùng khớp định nghĩa mà danh sách ở msg#9 dùng. Lệch nhau thì portal bày ra một hoá đơn mà
     * endpoint này trả 404, và khách là người phát hiện.
     */
    InvoicePortalQuery.InvoiceView requireInvoiceInScope(ShareLinkScope scope, String invoiceId);

    /**
     * msg#50-51 vs #52 — quyết định phục vụ file đã lưu hay phải dựng lại.
     *
     * <p>Điều kiện của diagram: {@code [invoice có filePath và không VOID]} thì redirect thẳng file gốc;
     * mọi trường hợp còn lại rơi xuống nhánh render. Lưu ý <b>VOID KHÔNG bị 404</b> — nó chỉ mất đường
     * tắt và phải render lại. Đọc nhầm chỗ này thành "VOID thì chặn" là đổi hành vi mà diagram không nói.
     */
    record ServeDecision(boolean useStoredFile, String storedFileLocation) {
    }

    ServeDecision decideHowToServe(InvoicePortalQuery.InvoiceView invoice);

    /**
     * Ánh xạ hoá đơn sang DTO của khách — <b>đường DUY NHẤT</b>, dùng chung cho danh sách msg#9 và tờ PDF
     * msg#52. Hai bản sao của phép whitelist này là một cửa rò chờ sẵn.
     */
    xyz.hustlytasker.portal.dto.response.PortalSnapshotResponse.PortalInvoice toPortalInvoice(
            InvoicePortalQuery.InvoiceView invoice, java.util.List<InvoicePortalQuery.InvoiceItemView> rawItems);

    /**
     * Như trên, nhưng tự nạp các dòng — dùng cho đường PDF, nơi chỉ có đúng một hoá đơn.
     *
     * <p>F14 Giai đoạn C (2026-09-01): kiểu trả về đổi sang {@link xyz.hustlytasker.portal.pdf.InvoicePdfData}
     * (7 trường renderer thật sự đọc, xem {@code portal.pdf.package-info}) thay vì
     * {@code PortalSnapshotResponse.PortalInvoice}.
     *
     * <p>QA R3 VQ-07 (2026-10-09): impl dùng {@code portal.pdf.IssuedInvoicePdf.of} — phép ánh xạ hoá đơn đã lưu → PDF DUY
     * NHẤT, chung với đường admin — đọc snapshot qua cùng whitelist {@code IssuedInvoiceSnapshot} mà {@link #toPortalInvoice}
     * dùng; issuer lấy từ snapshot lúc phát hành, VOID lấy từ status.
     */
    xyz.hustlytasker.portal.pdf.InvoicePdfData loadForPdf(InvoicePortalQuery.InvoiceView invoice);

    /**
     * msg#50/#54 {@code audit share_link.invoice_downloaded} — nguyên văn diagram, gọi Ở CẢ HAI nhánh phục
     * vụ (redirect file đã lưu VÀ render lại), với {@code generated} phân biệt nhánh nào. Không gọi khi
     * render thất bại (msg#53): dựng lỗi thì chưa có gì được "tải".
     */
    void auditDownload(ShareLinkScope scope, InvoicePortalQuery.InvoiceView invoice, boolean generated);
}
