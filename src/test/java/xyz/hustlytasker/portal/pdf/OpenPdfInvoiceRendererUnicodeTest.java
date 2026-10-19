package xyz.hustlytasker.portal.pdf;

import com.lowagie.text.PageSize;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PRTokeniser;
import com.lowagie.text.pdf.PdfContentParser;
import com.lowagie.text.pdf.PdfDictionary;
import com.lowagie.text.pdf.PdfName;
import com.lowagie.text.pdf.PdfNumber;
import com.lowagie.text.pdf.PdfObject;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Owner decision 2026-10-19 (release report question 1): the invoice PDF embeds Noto Sans, so Vietnamese letters (ệ, ố, đ,
 * Đ, ...) and the dong sign "₫" print — with Helvetica they were silently dropped (finding 17). Proved the way the client
 * reads the file: render, then extract the text back from the PDF ({@link PdfTextExtractor}) and find every string intact;
 * and check the file itself — every font is an embedded Noto Sans subset (no standard Helvetica left), on a US Letter page.
 */
class OpenPdfInvoiceRendererUnicodeTest {

    private final OpenPdfInvoiceRenderer renderer = new OpenPdfInvoiceRenderer();

    private static InvoicePdfData.InvoicePdfDataBuilder vietnameseSheet() {
        return InvoicePdfData.builder()
                .issuerName("Công ty TNHH Ánh Dương")
                .issuerAddress("12 Lý Thường Kiệt\nQuận Hoàn Kiếm, Hà Nội")
                .issuerEmail("ketoan@anhduong.vn")
                .title("HOÁ ĐƠN DỊCH VỤ")
                .invoiceNumber("INV-2026-VN000001")
                .issueDate(LocalDateTime.of(2026, 10, 19, 9, 0))
                .dueDate(LocalDateTime.of(2026, 11, 18, 0, 0))
                .dueDateLabel("Hạn thanh toán")
                .poReference("Đơn hàng số 47")
                .billTo(new IssuedClientSnapshot("Nguyễn Thị Phương Thảo", "Số 1 Phố Huế\nĐống Đa, Hà Nội",
                        "thao.nguyen@example.vn"))
                .currency("₫")
                .subtotal(new BigDecimal("1500000"))
                .discountPercent(new BigDecimal("10"))
                .discountAmount(new BigDecimal("150000"))
                .taxPercent(new BigDecimal("8"))
                .taxAmount(new BigDecimal("108000"))
                .depositApplied(new BigDecimal("458000"))
                .totalDue(new BigDecimal("1000000"))
                .notes("Cảm ơn quý khách đã tin tưởng — hẹn gặp lại!")
                .terms("Thanh toán trong vòng 30 ngày. Quá hạn tính phí 2%/tháng.")
                .billing(PortalBillingInfo.builder().beneficiaryName("NGUYỄN VĂN ĐỨC").bankName("Ngân hàng Ngoại thương Việt Nam")
                        .accountNumber("0011 2233 44").swiftCode("BFTVVNVX").address("198 Trần Quang Khải, Hà Nội")
                        .currency("₫").build())
                .items(List.of(
                        InvoicePdfItem.builder().description("Dựng phim quảng cáo — bản cuối").quantity(1)
                                .unitPrice(new BigDecimal("1000000")).amount(new BigDecimal("1000000"))
                                .groupLabel("Thương hiệu Phở Ngon").build(),
                        InvoicePdfItem.builder().description("Chỉnh màu & âm thanh (đợt 2)").quantity(2)
                                .unitPrice(new BigDecimal("250000")).amount(new BigDecimal("500000"))
                                .groupLabel("Thương hiệu Phở Ngon").build()));
    }

    private static String text(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        PdfTextExtractor extractor = new PdfTextExtractor(reader);
        StringBuilder all = new StringBuilder();
        for (int page = 1; page <= reader.getNumberOfPages(); page++) {
            all.append(extractor.getTextFromPage(page)).append('\n');
        }
        return all.toString();
    }

    @Test
    void vietnameseTextAndTheDongSign_printIntact_inEveryBlockOfTheSheet() throws Exception {
        String text = text(renderer.render(vietnameseSheet().build()));

        assertThat(text).as(text).contains(
                // header: issuer block and title
                "Công ty TNHH Ánh Dương", "12 Lý Thường Kiệt", "Quận Hoàn Kiếm, Hà Nội", "HOÁ ĐƠN DỊCH VỤ",
                // BILL TO and the dates block (the due label is upper-cased: Unicode upper case, Vietnamese kept)
                "Nguyễn Thị Phương Thảo", "Số 1 Phố Huế", "Đống Đa, Hà Nội", "HẠN THANH TOÁN", "Đơn hàng số 47",
                // the table: group heading, descriptions; a dong figure prints "1.500.000 đ" (owner decision 2026-10-20)
                "Thương hiệu Phở Ngon", "Dựng phim quảng cáo — bản cuối", "Chỉnh màu & âm thanh (đợt 2)",
                "1.000.000 đ", "250.000 đ", "500.000 đ",
                // totals
                "1.500.000 đ", "Discount (10%)", "-150.000 đ", "Tax (8%)", "108.000 đ", "Less Deposit", "-458.000 đ",
                "Total Due",
                // free text and payment information
                "Cảm ơn quý khách đã tin tưởng — hẹn gặp lại!", "Thanh toán trong vòng 30 ngày. Quá hạn tính phí 2%/tháng.",
                "Beneficiary: NGUYỄN VĂN ĐỨC", "Bank: Ngân hàng Ngoại thương Việt Nam", "Bank Address: 198 Trần Quang Khải, Hà Nội");
        // Every accented letter survived: nothing was dropped and nothing was decomposed into base + mark.
        for (String word : List.of("ệ", "ố", "đ", "Đ", "ư", "ơ", "ạ", "ả", "ặ", "ợ", "Ứ")) {
            assertThat(text).as("\"" + word + "\" printed").contains(word);
        }
        assertThat(text).doesNotContain("Nguy n").doesNotContain("Thng hiu");
    }

    @Test
    void mixedVietnameseEnglishAndNumbers_printInOrder() throws Exception {
        // A full-width line (notes) and a table cell, each mixing the three, plus a Vietnamese + English BILL TO name.
        String note = "Edit video Tết 2027 — 3 bản (16:9, 9:16, 1:1), giá USD 1,250.50 + ₫500.000";
        String line = "Tết 2027 teaser — bản 2, 30s";
        String text = text(renderer.render(InvoicePdfData.builder()
                .issuerName("Lumen Agency").invoiceNumber("INV-MIX-1").issueDate(LocalDateTime.of(2026, 10, 19, 9, 0))
                .currency("USD").subtotal(new BigDecimal("1250.50")).totalDue(new BigDecimal("1250.50"))
                .billTo(new IssuedClientSnapshot("Phạm Quốc Bảo (Bao Pham) – Studio 42", null, null))
                .notes(note)
                .items(List.of(InvoicePdfItem.builder().description(line).quantity(3).unitPrice(new BigDecimal("416.83"))
                        .amount(new BigDecimal("1250.50")).build()))
                .build()));

        assertThat(text).as(text).contains(note, line, "Phạm Quốc Bảo (Bao Pham) – Studio 42", "USD416.83", "USD1250.50",
                "INV-MIX-1", "19/10/2026", "On Receipt", "Lumen Agency");
    }

    @Test
    void everyFontIsAnEmbeddedNotoSansSubset_onAUsLetterPage() throws Exception {
        PdfReader reader = new PdfReader(renderer.render(vietnameseSheet().voided(false).build()));

        Rectangle page = reader.getPageSize(1);
        assertThat(page.getWidth()).isEqualTo(PageSize.LETTER.getWidth()); // 612 pt — owner: keep US Letter
        assertThat(page.getHeight()).isEqualTo(PageSize.LETTER.getHeight()); // 792 pt

        Set<String> fonts = new HashSet<>();
        List<String> problems = new ArrayList<>();
        for (int p = 1; p <= reader.getNumberOfPages(); p++) {
            PdfDictionary resources = reader.getPageN(p).getAsDict(PdfName.RESOURCES);
            PdfDictionary fontDict = resources.getAsDict(PdfName.FONT);
            for (PdfName key : fontDict.getKeys()) {
                PdfDictionary font = fontDict.getAsDict(key);
                String base = font.getAsName(PdfName.BASEFONT).toString();
                fonts.add(base);
                // Type0 / Identity-H: the Unicode route, and the descendant carries the embedded file (FontFile2).
                if (!PdfName.TYPE0.equals(font.getAsName(PdfName.SUBTYPE))) {
                    problems.add(base + " is not a Type0 font");
                    continue;
                }
                if (!"/Identity-H".equals(String.valueOf(font.getAsName(PdfName.ENCODING)))) {
                    problems.add(base + " is not Identity-H");
                }
                if (font.get(PdfName.TOUNICODE) == null) {
                    problems.add(base + " has no ToUnicode map (text could not be copied)");
                }
                PdfDictionary descendant = font.getAsArray(PdfName.DESCENDANTFONTS).getAsDict(0);
                PdfDictionary descriptor = descendant.getAsDict(PdfName.FONTDESCRIPTOR);
                if (descriptor.get(PdfName.FONTFILE2) == null) {
                    problems.add(base + " is not embedded");
                }
            }
        }
        assertThat(problems).isEmpty();
        // Both faces, each a subset ("ABCDEF+NotoSans-..."); no standard 14 font (Helvetica) is referenced any more.
        assertThat(fonts).allMatch(f -> f.matches("/[A-Z]{6}\\+NotoSans-(Regular|Bold)"), "subset Noto Sans: " + fonts);
        assertThat(fonts).anyMatch(f -> f.endsWith("NotoSans-Regular")).anyMatch(f -> f.endsWith("NotoSans-Bold"));
    }

    @Test
    void theVoidAndPreviewStamps_andTheVoidTitle_stillPrint_withTheEmbeddedFont() throws Exception {
        String voided = text(renderer.render(vietnameseSheet().voided(true).build()));
        assertThat(voided).contains("HOÁ ĐƠN DỊCH VỤ", "VOID", "Voided — nothing is due", "Nguyễn Thị Phương Thảo")
                .doesNotContain("PAYMENT INFORMATION").doesNotContain("NGUYỄN VĂN ĐỨC");

        String preview = text(renderer.render(vietnameseSheet().preview(true).build()));
        assertThat(preview).contains("PREVIEW", "HOÁ ĐƠN DỊCH VỤ", "PAYMENT INFORMATION");
    }

    /**
     * Review 2026-10-19: OpenPDF positions no combining mark, so text stored decomposed (NFD: base letter + combining
     * accents) printed with its marks shifted or stacked. Bank details, the default BILL TO / agency name, older line
     * descriptions and the generate-pdf payload reach the renderer as stored — the renderer composes (NFC) every text.
     */
    @Test
    void decomposedText_printsComposed_inEveryBlock() throws Exception {
        PortalBillingInfo bank = PortalBillingInfo.builder().beneficiaryName(nfd("NGUYỄN VĂN ĐỨC"))
                .bankName(nfd("Ngân hàng Ngoại thương Việt Nam")).accountNumber("0011 2233 44").swiftCode("BFTVVNVX")
                .address(nfd("198 Trần Quang Khải, Hà Nội")).currency("₫").build();
        InvoicePdfData sheet = vietnameseSheet()
                .issuerName(nfd("Công ty TNHH Ánh Dương"))
                .title(nfd("HOÁ ĐƠN DỊCH VỤ"))
                .dueDateLabel(nfd("Hạn thanh toán"))
                .billTo(new IssuedClientSnapshot(nfd("Nguyễn Thị Phương Thảo"), nfd("Số 1 Phố Huế\nĐống Đa, Hà Nội"), null))
                .notes(nfd("Cảm ơn quý khách đã tin tưởng"))
                .paymentLink("https://pay.example.com/thanh-to" + nfd("á") + "n")
                .billing(bank)
                .items(List.of(InvoicePdfItem.builder().description(nfd("Dựng phim quảng cáo — bản cuối")).quantity(1)
                        .unitPrice(new BigDecimal("1500000")).amount(new BigDecimal("1500000"))
                        .groupLabel(nfd("Thương hiệu Phở Ngon")).build()))
                .build();
        assertThat(sheet.billing().beneficiaryName()).as("the input really is decomposed").isNotEqualTo("NGUYỄN VĂN ĐỨC")
                .containsPattern("\\p{Mn}");

        String text = text(renderer.render(sheet));

        assertThat(text).as(text).contains("Công ty TNHH Ánh Dương", "HOÁ ĐƠN DỊCH VỤ", "HẠN THANH TOÁN",
                "Nguyễn Thị Phương Thảo", "Số 1 Phố Huế", "Đống Đa, Hà Nội", "Thương hiệu Phở Ngon",
                "Dựng phim quảng cáo — bản cuối", "Cảm ơn quý khách đã tin tưởng", "Beneficiary: NGUYỄN VĂN ĐỨC",
                "Bank: Ngân hàng Ngoại thương Việt Nam", "Bank Address: 198 Trần Quang Khải, Hà Nội",
                "https://pay.example.com/thanh-toán");
        assertThat(text).as("no combining mark left: every letter printed as one precomposed glyph")
                .doesNotContainPattern("\\p{Mn}");
    }

    /**
     * Review 2026-10-19: the 22 pt title had the line spacing Helvetica's marks-free capitals allowed (1.0 x size; VOID at
     * the paragraph's default 16 pt). With the Vietnamese marks Noto Sans prints, a wrapped title stacked the dot of "Ị" on
     * the breve of "Ă", and VOID sat on the dot under the title. Read back from the page's content stream: every line of
     * the title (and VOID) is at least 1.3 x 22 pt under the one above.
     */
    @Test
    void aWrappedVietnameseTitle_andVoid_keepClearOfEachOther() throws Exception {
        String wrapping = "HOÁ ĐƠN GIÁ TRỊ GIA TĂNG"; // ~307 pt at 22 pt bold, in a ~248 pt cell: two lines
        float minGap = 1.3f * 22f;

        List<Float> plain = baselines(renderer.render(vietnameseSheet().title(wrapping).build()), 22f);
        assertThat(plain).as("two title lines: " + plain).hasSize(2);
        assertThat(plain.get(0) - plain.get(1)).as("title line gap " + plain).isGreaterThanOrEqualTo(minGap);

        List<Float> voided = baselines(renderer.render(vietnameseSheet().title(wrapping).voided(true).build()), 22f);
        assertThat(voided).as("two title lines and VOID: " + voided).hasSize(3);
        for (int i = 1; i < voided.size(); i++) {
            assertThat(voided.get(i - 1) - voided.get(i)).as("gap above line " + i + " " + voided).isGreaterThanOrEqualTo(minGap);
        }

        // A one-line title stays where it was (top margin 54 pt, cell padding 2 pt): its baseline moves ~1.5 pt, to the
        // font's ascender (1.069 em) under the cell top — the marks above its capitals stay inside the cell.
        List<Float> oneLine = baselines(renderer.render(vietnameseSheet().build()), 22f);
        assertThat(oneLine).hasSize(1);
        float fromCellTop = (792f - 54f - 2f) - oneLine.get(0);
        assertThat(fromCellTop).as("baseline under the cell top").isBetween(22f, 24f);
    }

    private static String nfd(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD);
    }

    /**
     * The distinct baselines (y, pt) of the text page 1 draws at {@code size} pt, top first — read from the content stream
     * (text matrix / line moves), so the watermark (140 / 110 pt) and the body (≤ 12 pt) are left out.
     */
    private static List<Float> baselines(byte[] pdf, float size) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        PdfContentParser parser = new PdfContentParser(new PRTokeniser(reader.getPageContent(1)));
        List<PdfObject> ops = new ArrayList<>();
        float fontSize = 0f;
        float lineY = 0f;
        float leading = 0f;
        java.util.TreeSet<Float> ys = new java.util.TreeSet<>(java.util.Comparator.reverseOrder());
        while (!parser.parse(ops).isEmpty()) {
            String op = ops.get(ops.size() - 1).toString();
            switch (op) {
                case "BT" -> lineY = 0f;
                case "Tf" -> fontSize = ((PdfNumber) ops.get(1)).floatValue();
                case "Tm" -> lineY = ((PdfNumber) ops.get(5)).floatValue();
                case "Td" -> lineY += ((PdfNumber) ops.get(1)).floatValue();
                case "TD" -> {
                    leading = -((PdfNumber) ops.get(1)).floatValue();
                    lineY += ((PdfNumber) ops.get(1)).floatValue();
                }
                case "TL" -> leading = ((PdfNumber) ops.get(0)).floatValue();
                case "T*" -> lineY -= leading;
                case "'", "\"" -> {
                    lineY -= leading;
                    if (Math.abs(fontSize - size) < 0.01f) {
                        ys.add(Math.round(lineY * 100f) / 100f);
                    }
                }
                case "Tj", "TJ" -> {
                    if (Math.abs(fontSize - size) < 0.01f) {
                        ys.add(Math.round(lineY * 100f) / 100f);
                    }
                }
                default -> { }
            }
        }
        return List.copyOf(ys);
    }

    @Test
    void theFontsAreSubset_soTheFileStaysSmall() {
        byte[] pdf = renderer.render(vietnameseSheet().build());
        // The two faces weigh ~860 KB; only the glyphs the sheet uses travel in the file.
        assertThat(pdf.length).isLessThan(150_000);
    }

    @Test
    void concurrentRenders_shareTheFonts_safely() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                String who = "Khách hàng số " + i + " — Đặng Thị Hồng";
                results.add(pool.submit(() -> text(renderer.render(vietnameseSheet()
                        .billTo(new IssuedClientSnapshot(who, null, null)).build()))));
            }
            for (int i = 0; i < results.size(); i++) {
                assertThat(results.get(i).get(60, TimeUnit.SECONDS))
                        .contains("Khách hàng số " + i + " — Đặng Thị Hồng", "HOÁ ĐƠN DỊCH VỤ", "1.500.000 đ");
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
