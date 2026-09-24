package xyz.hustlytasker.portal.pdf;

import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * msg#52 — dựng PDF bằng OpenPDF (LGPL, xem lý do chọn ở {@code pom.xml}).
 *
 * <p><b>Bố cục bám theo một tờ hoá đơn THẬT</b> (INV-2026-273): tiêu đề, khối BILL TO + số/ngày, bảng
 * DESCRIPTION/QTY/RATE/AMOUNT, Subtotal, Total Due, rồi khối PAYMENT INFORMATION. Đây không phải template
 * bịa theo trí nhớ — từng khối đối chiếu với file người dùng cung cấp 2026-08-27.
 *
 * <p><b>🚫 KHÔNG có dòng thuế</b> — A13, user chốt: nghiệp vụ không áp thuế, và tờ hoá đơn thật đi thẳng
 * từ Subtotal sang Total Due. Một template "cho đầy đủ" sẽ in {@code Tax: $0.00}, thứ bản gốc không có,
 * tức đổi thứ khách nhìn thấy — §1.1 cấm. Đừng thêm vào.
 *
 * <p><b>Font: dùng font chuẩn PDF (Helvetica), KHÔNG nhúng font.</b> Hệ quả phải biết: Helvetica là
 * WinAnsi, nên <b>không hiển thị được tiếng Việt có dấu</b>. Hiện tại chấp nhận được vì mọi chữ trên tờ
 * hoá đơn thật đều là tiếng Anh/không dấu (mô tả dịch vụ, tên ngân hàng, tên người nhận viết hoa không
 * dấu). Nếu sau này có khách hoặc mô tả mang dấu tiếng Việt, PHẢI nhúng một font Unicode (vd DejaVuSans)
 * — chữ sẽ mất dấu chứ không nổ lỗi, nên lỗi này im lặng và chỉ khách nhìn thấy. Đã ghi thành rủi ro ở
 * checklist Giai đoạn E.
 *
 * <p>F14 Giai đoạn C (2026-09-01): dời từ {@code portal.service.impl} sang {@code portal.pdf} và đổi
 * input từ {@code PortalSnapshotResponse.PortalInvoice} sang {@link InvoicePdfData} — LOGIC RENDER KHÔNG
 * ĐỔI, chỉ đổi tên kiểu tham số (7 field renderer thật sự đọc, giống hệt trước). Cho phép {@code finance}
 * (msg#31-40) tái sử dụng đúng bean này qua {@code NamedInterface("pdf")} thay vì dựng OpenPDF lần hai.
 */
@Slf4j
@Component
public class OpenPdfInvoiceRenderer implements InvoicePdfRenderer {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private static final Font H1 = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 22, Color.BLACK);
    private static final Font LABEL = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 9, new Color(110, 110, 110));
    private static final Font BODY = FontFactory.getFont(FontFactory.HELVETICA, 10, Color.BLACK);
    private static final Font BODY_BOLD = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 10, Color.BLACK);
    private static final Font TOTAL = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 12, Color.BLACK);

    @Override
    public byte[] render(InvoicePdfData inv) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.LETTER, 54, 54, 54, 54);
        try {
            PdfWriter.getInstance(doc, out);
            doc.open();

            doc.add(header(inv));
            doc.add(billTo(inv));
            doc.add(itemsTable(inv));
            doc.add(totals(inv));
            if (inv.billing() != null) {
                doc.add(paymentInformation(inv.billing()));
            }
            doc.close();
            return out.toByteArray();
        } catch (RuntimeException e) {
            // Không để lộ chi tiết nội bộ ra ngoài; msg#53 của diagram cũng chỉ trả một lỗi chung.
            log.error("portal.invoice.render_failed invoiceNumber={}", inv.invoiceNumber(), e);
            throw new AppException(ErrorCode.PORTAL_INVOICE_PDF_RENDER_FAILED);
        }
    }

    /**
     * OC F1 (BG6) — D-OC-4: tờ hoá đơn đứng tên agency phát hành. Trước đây ô này in cứng "Agency Manager" (tên sản
     * phẩm cũ) cho mọi agency. Thiếu tên ⇒ tên người thụ hưởng trên khối thanh toán ⇒ để trống.
     */
    private static String issuer(InvoicePdfData inv) {
        if (inv.issuerName() != null && !inv.issuerName().isBlank()) {
            return inv.issuerName().trim();
        }
        String beneficiary = inv.billing() == null ? null : inv.billing().beneficiaryName();
        return beneficiary == null ? "" : beneficiary.trim();
    }

    private PdfPTable header(InvoicePdfData inv) {
        PdfPTable t = fullWidth(new float[]{1f, 1f});
        t.addCell(borderless(new Phrase(issuer(inv), BODY_BOLD), Element.ALIGN_LEFT));
        t.addCell(borderless(new Phrase("INVOICE", H1), Element.ALIGN_RIGHT));
        t.setSpacingAfter(18f);
        return t;
    }

    /**
     * Khối BILL TO (trái) và số/ngày hoá đơn (phải), mỗi bên là MỘT ô chứa nhiều dòng.
     *
     * <p>Bản đầu dùng nhiều hàng với ô rỗng {@code Phrase(" ")} để căn — và render ra sai: các hàng co
     * lại, "DESCRIPTION" của bảng bên dưới chen lên ngang khối này. Phát hiện bằng cách RENDER THẬT rồi
     * đọc lại bằng pdftotext, không phải bằng đọc code. Một ô nhiều dòng thì không có gì để co.
     */
    private PdfPTable billTo(InvoicePdfData inv) {
        PdfPTable t = fullWidth(new float[]{1.2f, 1f});

        Paragraph left = new Paragraph();
        left.add(new Phrase("BILL TO", LABEL));

        Paragraph right = new Paragraph();
        right.add(new Phrase("# " + nz(inv.invoiceNumber()) + "\n", BODY_BOLD));
        right.add(new Phrase("DATE  "
                + (inv.issueDate() == null ? "" : inv.issueDate().format(DATE)) + "\n", BODY));
        right.add(new Phrase("DUE DATE  "
                + (inv.dueDate() == null ? "On Receipt" : inv.dueDate().format(DATE)), BODY));

        // COMPOSITE MODE (`addElement`) cho ô nhiều dòng — trong mode này căn lề nằm trên Paragraph,
        // không nằm trên cell.
        //
        // ⚠️ GHI LẠI VÌ SUÝT SỬA NHẦM: `pdftotext -layout` dựng lại tờ này trông như thể "DESCRIPTION"
        // đè ngang "DUE DATE", và tôi đã đổi sang composite mode để "vá" cái đó. Đo lại bằng
        // `pdftotext -table` (tối ưu cho bảng) thì bố cục VỐN ĐÃ ĐÚNG ngay từ text-mode — `-layout`
        // mới là thứ dựng sai với PDF nhiều bảng. Composite mode vẫn được giữ vì nó đúng hơn cho ô
        // nhiều dòng, nhưng nó KHÔNG sửa lỗi nào cả.
        //
        // Cách kiểm bố cục cho lần sau: `pdftotext -table file.pdf -`, ĐỪNG dùng `-layout`.
        left.setAlignment(Element.ALIGN_LEFT);
        right.setAlignment(Element.ALIGN_RIGHT);

        PdfPCell lc = new PdfPCell();
        lc.addElement(left);
        lc.setBorder(com.lowagie.text.Rectangle.NO_BORDER);
        PdfPCell rc = new PdfPCell();
        rc.addElement(right);
        rc.setBorder(com.lowagie.text.Rectangle.NO_BORDER);

        t.addCell(lc);
        t.addCell(rc);
        t.setSpacingAfter(24f);
        return t;
    }

    private PdfPTable itemsTable(InvoicePdfData inv) {
        PdfPTable t = fullWidth(new float[]{5f, 1f, 1.6f, 1.6f});
        t.setSpacingAfter(10f);

        t.addCell(headerCell("DESCRIPTION", Element.ALIGN_LEFT));
        t.addCell(headerCell("QTY", Element.ALIGN_CENTER));
        t.addCell(headerCell("RATE", Element.ALIGN_RIGHT));
        t.addCell(headerCell("AMOUNT", Element.ALIGN_RIGHT));

        List<InvoicePdfItem> items = inv.items() == null ? List.of() : inv.items();
        for (InvoicePdfItem it : items) {
            t.addCell(bodyCell(nz(it.description()), Element.ALIGN_LEFT));
            t.addCell(bodyCell(it.quantity() == null ? "" : it.quantity().toString(), Element.ALIGN_CENTER));
            t.addCell(bodyCell(amount(inv.currency(), it.unitPrice()), Element.ALIGN_RIGHT));
            t.addCell(bodyCell(amount(inv.currency(), it.amount()), Element.ALIGN_RIGHT));
        }
        return t;
    }

    /**
     * Subtotal rồi thẳng tới Total Due — KHÔNG dòng thuế (A13).
     *
     * <p><b>Subtotal lấy từ giá trị ĐÃ CHỐT lúc phát hành, không tự cộng lại từ các dòng.</b> Bản đầu
     * cộng lại và render ra "Subtotal 0.00" ngay cạnh "Total Due 45.00" cho một hoá đơn chưa có dòng nào
     * — một mâu thuẫn mà khách nhìn là thấy. Hoá đơn là chứng từ: số trên đó phải là số đã chốt, không
     * phải số tính lại tại thời điểm in.
     */
    private PdfPTable totals(InvoicePdfData inv) {
        PdfPTable t = fullWidth(new float[]{5f, 2f, 1.6f});
        t.setSpacingAfter(26f);
        t.addCell(borderless(new Phrase("", BODY), Element.ALIGN_LEFT));
        t.addCell(borderless(new Phrase("Subtotal", BODY), Element.ALIGN_RIGHT));
        t.addCell(borderless(new Phrase(amount(inv.currency(), inv.subtotal()), BODY), Element.ALIGN_RIGHT));

        t.addCell(borderless(new Phrase("", BODY), Element.ALIGN_LEFT));
        t.addCell(borderless(new Phrase("Total Due", TOTAL), Element.ALIGN_RIGHT));
        t.addCell(borderless(new Phrase(amount(inv.currency(), inv.totalDue()), TOTAL), Element.ALIGN_RIGHT));
        return t;
    }

    private Paragraph paymentInformation(PortalBillingInfo b) {
        Paragraph p = new Paragraph();
        p.add(new Phrase("PAYMENT INFORMATION\n", LABEL));
        addLine(p, "Beneficiary: ", b.beneficiaryName());
        addLine(p, "Bank: ", b.bankName());
        addLine(p, "Account No: ", b.accountNumber());
        addLine(p, "SWIFT/BIC: ", b.swiftCode());
        addLine(p, "Bank Address: ", b.address());
        return p;
    }

    private void addLine(Paragraph p, String label, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        p.add(new Phrase("\n" + label + value, BODY));
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private PdfPTable fullWidth(float[] widths) {
        PdfPTable t = new PdfPTable(widths);
        t.setWidthPercentage(100f);
        return t;
    }

    private PdfPCell borderless(Phrase phrase, int align) {
        PdfPCell c = new PdfPCell(phrase);
        c.setBorder(com.lowagie.text.Rectangle.NO_BORDER);
        c.setHorizontalAlignment(align);
        c.setPaddingBottom(3f);
        return c;
    }

    private PdfPCell headerCell(String text, int align) {
        PdfPCell c = new PdfPCell(new Phrase(text, LABEL));
        c.setBorder(com.lowagie.text.Rectangle.BOTTOM);
        c.setBorderColor(new Color(190, 190, 190));
        c.setHorizontalAlignment(align);
        c.setPaddingBottom(6f);
        return c;
    }

    private PdfPCell bodyCell(String text, int align) {
        PdfPCell c = new PdfPCell(new Phrase(text, BODY));
        c.setBorder(com.lowagie.text.Rectangle.BOTTOM);
        c.setBorderColor(new Color(235, 235, 235));
        c.setHorizontalAlignment(align);
        c.setPaddingTop(6f);
        c.setPaddingBottom(6f);
        return c;
    }

    /**
     * Hoá đơn thật in "$45.00". {@code currency} lấy từ {@code billingSnapshot}; khi thiếu thì in số trần
     * chứ KHÔNG đoán ký hiệu — in nhầm đơn vị tiền trên một hoá đơn tệ hơn hẳn là không in gì.
     */
    private String amount(String currency, BigDecimal v) {
        if (v == null) {
            return "";
        }
        String n = v.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
        return (currency == null || currency.isBlank()) ? n : currency + n;
    }

    private String nz(String s) {
        return s == null ? "" : s;
    }
}
