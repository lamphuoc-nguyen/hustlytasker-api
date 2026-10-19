package xyz.hustlytasker.portal.pdf;

import com.lowagie.text.PageSize;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PRTokeniser;
import com.lowagie.text.pdf.PdfArray;
import com.lowagie.text.pdf.PdfContentParser;
import com.lowagie.text.pdf.PdfDictionary;
import com.lowagie.text.pdf.PdfName;
import com.lowagie.text.pdf.PdfNumber;
import com.lowagie.text.pdf.PdfObject;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.PdfString;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Owner decision 2026-10-20 — line spacing for Vietnamese. With Noto Sans the PDF prints the tone marks, and the table cells
 * kept the line spacing of a marks-free Helvetica (1.0 × the size): on a wrapped description the marks above a line touched
 * the dot under the line above. Every line is now {@link OpenPdfInvoiceRenderer#LINE_HEIGHT_EM} × its size apart, read from
 * the embedded fonts' metrics. Proved on the file itself: every text run is read back from the content streams with its
 * position, font, size and decoded text ({@link Runs}), then
 * <ul>
 *   <li>consecutive lines of every block are at least the font's ascent + descent apart for that size;</li>
 *   <li>no two runs that share horizontal space overlap vertically, neither by the font's ascent/descent boxes nor by the
 *       ink of the glyphs actually printed (marks above capitals, dots below);</li>
 *   <li>200 wrapped Vietnamese lines paginate correctly: headings repeated, a group heading with its first line, the totals
 *       on one page, nothing printed in the margins, every line printed once.</li>
 * </ul>
 */
class OpenPdfInvoiceRendererLeadingTest {

    private final OpenPdfInvoiceRenderer renderer = new OpenPdfInvoiceRenderer();

    private static final float TOP = PageSize.LETTER.getHeight() - 54f;
    private static final float BOTTOM = 54f;

    /** Marks above capitals (stacked ones too) and below lower case: the hardest Vietnamese for line spacing. */
    private static final String MARKS = "ẪỖỮẶỴẬỘỢ ặộợụỵịẹ";

    private static String words(String tag, int count) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < count; i++) {
            b.append(i == 0 ? "" : " ").append(tag).append(i % 2 == 0 ? " ẪỖỮ ặộợ" : " ẶỴẬ ụỵị");
        }
        return b.toString();
    }

    /** Every block of the sheet with long, wrapped Vietnamese text, each block's lines tagged with its own word. */
    private static InvoicePdfData.InvoicePdfDataBuilder longSheet() {
        return InvoicePdfData.builder()
                .issuerName(words("Nhàphát", 6))
                .issuerAddress(words("Diachi", 8) + "\n" + words("Diachi", 4))
                .issuerEmail("ketoan@anhduong.vn")
                .title(words("TỔNGHỢP", 3))
                .invoiceNumber("INV-2026-VN-LEADING")
                .issueDate(LocalDateTime.of(2026, 10, 20, 9, 0))
                .dueDate(LocalDateTime.of(2026, 11, 19, 0, 0))
                .dueDateLabel("Hạn thanh toán")
                .poReference(words("Thamchieu", 5))
                .billTo(new IssuedClientSnapshot(words("Kháchhàng", 6), words("Noinhan", 8) + "\n" + words("Noinhan", 3),
                        "thao.nguyen@example.vn"))
                .currency("VND")
                .subtotal(new BigDecimal("4500000"))
                .discountPercent(new BigDecimal("10"))
                .discountAmount(new BigDecimal("450000"))
                .taxPercent(new BigDecimal("8"))
                .taxAmount(new BigDecimal("324000"))
                .depositApplied(new BigDecimal("374000"))
                .totalDue(new BigDecimal("4000000"))
                .notes(words("Ghichú", 14) + "\n" + words("Ghichú", 6))
                .terms(words("Quyđịnh", 14))
                .paymentLink("https://pay.example.vn/thanh-toán/" + "hoá-đơn-".repeat(12) + "2026")
                .billing(PortalBillingInfo.builder().beneficiaryName(words("Thụhưởng", 6))
                        .bankName(words("Ngânhàng", 7)).accountNumber("0011 2233 44").swiftCode("BFTVVNVX")
                        .address(words("Chinhánh", 9)).currency("VND").build())
                .items(List.of(
                        InvoicePdfItem.builder().description(words("Môtả", 9)).quantity(1)
                                .unitPrice(new BigDecimal("1500000")).amount(new BigDecimal("1500000"))
                                .groupLabel(words("Nhómdựán", 9)).build(),
                        InvoicePdfItem.builder().description(words("Môtả", 12) + "\n" + words("Môtả", 4)).quantity(2)
                                .unitPrice(new BigDecimal("1500000")).amount(new BigDecimal("3000000"))
                                .discountPercent(new BigDecimal("5")).groupLabel(words("Nhómdựán", 9)).build()));
    }

    /** The tag of each block → its font size. */
    private static final Map<String, Float> BLOCKS = new LinkedHashMap<>();

    static {
        BLOCKS.put("Nhàphát", 10f);      // issuer name (bold)
        BLOCKS.put("Diachi", 10f);       // issuer address
        BLOCKS.put("TỔNGHỢP", 22f);       // title
        BLOCKS.put("Thamchieu", 10f);    // PO / reference (dates block)
        BLOCKS.put("Kháchhàng", 10f);    // BILL TO name (bold)
        BLOCKS.put("Noinhan", 10f);      // BILL TO address
        BLOCKS.put("Nhómdựán", 10f);     // group heading (bold)
        BLOCKS.put("Môtả", 10f);         // line descriptions
        BLOCKS.put("Ghichú", 10f);       // NOTES
        BLOCKS.put("Quyđịnh", 10f);    // TERMS
        BLOCKS.put("Thụhưởng", 10f);     // PAYMENT INFORMATION: beneficiary
        BLOCKS.put("Chinhánh", 10f);     // PAYMENT INFORMATION: bank address
    }

    @Test
    void theLineHeight_comesFromTheEmbeddedFontsMetrics() {
        float typo = OpenPdfInvoiceRenderer.REGULAR.getFontDescriptor(BaseFont.ASCENT, 1f)
                - OpenPdfInvoiceRenderer.REGULAR.getFontDescriptor(BaseFont.DESCENT, 1f);
        // Noto Sans 2.015: ascender 1069, descender -293, line gap 0 (per 1000 units).
        assertThat(typo).isCloseTo(1.362f, org.assertj.core.data.Offset.offset(0.001f));
        assertThat(OpenPdfInvoiceRenderer.LINE_HEIGHT_EM).isGreaterThanOrEqualTo(typo);
        for (float size : new float[]{9f, 10f, 12f, 22f}) {
            assertThat(OpenPdfInvoiceRenderer.leading(size)).isEqualTo(OpenPdfInvoiceRenderer.LINE_HEIGHT_EM * size);
        }
    }

    @Test
    void everyBlockWrapsVietnamese_withItsLinesAtLeastAscentPlusDescentApart() throws Exception {
        for (boolean voided : new boolean[]{false, true}) {
            Runs runs = Runs.read(renderer.render(longSheet().voided(voided).build()));
            Map<String, Integer> linesPerBlock = new LinkedHashMap<>();
            for (Map.Entry<String, Float> block : BLOCKS.entrySet()) {
                if (voided && (block.getKey().equals("Thụhưởng") || block.getKey().equals("Chinhánh"))) {
                    continue; // no PAYMENT INFORMATION on a void invoice
                }
                float size = block.getValue();
                float min = (Runs.ascent(size) + Runs.descent(size));
                List<Run> lines = runs.all.stream().filter(r -> r.text.contains(block.getKey()) && r.size == size).toList();
                Map<Integer, List<Float>> baselinesByPage = new HashMap<>();
                for (Run r : lines) {
                    baselinesByPage.computeIfAbsent(r.page, p -> new ArrayList<>()).add(r.y);
                }
                int count = 0;
                for (List<Float> ys : baselinesByPage.values()) {
                    TreeSet<Float> distinct = new TreeSet<>(java.util.Comparator.reverseOrder());
                    ys.forEach(y -> distinct.add(Math.round(y * 100f) / 100f));
                    count += distinct.size();
                    Float above = null;
                    for (Float y : distinct) {
                        if (above != null && above - y < 3 * size) { // the next line of the same block
                            assertThat(above - y).as(block.getKey() + " line distance at " + size + " pt (voided=" + voided
                                    + ")").isGreaterThanOrEqualTo(min - 0.01f);
                        }
                        above = y;
                    }
                }
                linesPerBlock.put(block.getKey(), count);
            }
            // The test means something: every block really wrapped (or had several lines).
            assertThat(linesPerBlock).as("lines per block").allSatisfy((tag, n) -> assertThat(n).as(tag).isGreaterThanOrEqualTo(2));
            runs.assertNoTwoLinesTouch();
        }
    }

    @Test
    void theTitleAndVoid_keepTheirFontsLineDistance() throws Exception {
        Runs runs = Runs.read(renderer.render(longSheet().title("HOÁ ĐƠN GIÁ TRỊ GIA TĂNG").voided(true).build()));
        List<Float> ys = runs.all.stream().filter(r -> r.size == 22f).map(r -> r.y).distinct()
                .sorted(java.util.Comparator.reverseOrder()).toList();
        assertThat(ys).as("two title lines and VOID").hasSize(3);
        for (int i = 1; i < ys.size(); i++) {
            assertThat(ys.get(i - 1) - ys.get(i)).isGreaterThanOrEqualTo(Runs.ascent(22f) + Runs.descent(22f) - 0.01f);
        }
    }

    @Test
    void twoHundredWrappedVietnameseLines_paginateCorrectly() throws Exception {
        List<InvoicePdfItem> items = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            String n = String.format("%03d", i);
            items.add(InvoicePdfItem.builder()
                    .description("Dòng" + n + " dựng phim quảng cáo bản cuối — chỉnh màu, âm thanh, phụ đề tiếng Việt "
                            + MARKS + (i % 3 == 0 ? " và thêm một đoạn mô tả dài để dòng này xuống hàng thêm lần nữa" : ""))
                    .quantity(1).unitPrice(new BigDecimal("150000")).amount(new BigDecimal("150000"))
                    .groupLabel("Nhóm" + (i / 7) + " thương hiệu Phở Ngon — " + MARKS).build());
        }
        byte[] pdf = renderer.render(InvoicePdfData.builder()
                .issuerName("Công ty TNHH Ánh Dương").invoiceNumber("INV-200").issueDate(LocalDateTime.of(2026, 10, 20, 9, 0))
                .currency("VND").subtotal(new BigDecimal("30000000")).totalDue(new BigDecimal("30000000"))
                .notes(words("Ghichú", 10)).items(items).build());
        Runs runs = Runs.read(pdf);

        assertThat(runs.pages).as("pages").isGreaterThanOrEqualTo(4);
        assertThat(new PdfReader(pdf).getPageSize(1).getHeight()).isEqualTo(PageSize.LETTER.getHeight()); // still Letter

        // Every line printed once (its first line carries its number).
        Map<String, Long> printed = runs.all.stream().filter(r -> r.text.matches(".*Dòng\\d{3}.*"))
                .map(r -> r.text.replaceAll(".*(Dòng\\d{3}).*", "$1")).collect(Collectors.groupingBy(s -> s, Collectors.counting()));
        assertThat(printed).hasSize(200).allSatisfy((k, v) -> assertThat(v).as(k).isEqualTo(1L));

        for (int page = 1; page <= runs.pages; page++) {
            int p = page;
            List<Run> onPage = runs.all.stream().filter(r -> r.page == p && r.size < 30f).toList();
            List<Run> descriptions = onPage.stream().filter(r -> r.text.contains("Dòng")).toList();
            // Headings repeated on every page that has lines, above them.
            if (!descriptions.isEmpty()) {
                Run heading = onPage.stream().filter(r -> r.text.equals("DESCRIPTION")).findFirst().orElse(null);
                assertThat(heading).as("DESCRIPTION heading on page " + p).isNotNull();
                assertThat(descriptions).allSatisfy(d -> assertThat(d.y).isLessThan(heading.y));
            }
            // A group heading never ends a page: a line of its group follows it on the same page.
            for (Run g : onPage.stream().filter(r -> r.text.startsWith("Nhóm")).toList()) {
                assertThat(descriptions).as("a line under " + g.text + " on page " + p).anyMatch(d -> d.y < g.y);
            }
            // Nothing in the margins: each run's font box stays within the page's text area.
            for (Run r : onPage) {
                assertThat(r.y + Runs.ascent(r.size)).as("top of " + r.text).isLessThanOrEqualTo(TOP + 0.01f);
                assertThat(r.y - Runs.descent(r.size)).as("bottom of " + r.text).isGreaterThanOrEqualTo(BOTTOM - 0.01f);
            }
        }
        // The totals on one page.
        int subtotal = runs.all.stream().filter(r -> r.text.equals("Subtotal")).findFirst().orElseThrow().page;
        int totalDue = runs.all.stream().filter(r -> r.text.equals("Total Due")).findFirst().orElseThrow().page;
        assertThat(totalDue).isEqualTo(subtotal);
        assertThat(runs.all).anyMatch(r -> r.text.equals("30.000.000 đ") && r.size == 12f);

        runs.assertNoTwoLinesTouch();
    }

    // ---- reading the PDF back ----------------------------------------------------------------------------------------

    /** One text-showing operator: where it starts and ends, its baseline, size, face and decoded text. */
    record Run(int page, float x0, float x1, float y, float size, BaseFont font, String text) {
    }

    /** Every text run of a PDF, read from the content streams (text matrix, line moves, glyph widths). */
    static final class Runs {
        final List<Run> all = new ArrayList<>();
        int pages;

        private static final Map<BaseFont, Map<Integer, int[]>> GLYPHS = new HashMap<>();

        /** glyph id → {Unicode code point, width per 1000} for one embedded face (lowest code point when shared). */
        private static synchronized Map<Integer, int[]> glyphs(BaseFont font) {
            return GLYPHS.computeIfAbsent(font, f -> {
                try {
                    // TrueTypeFont(Unicode).getMetricsTT(char) → {glyph id, width}: public, on a package-private class.
                    java.lang.reflect.Method metrics = f.getClass().getMethod("getMetricsTT", int.class);
                    metrics.setAccessible(true);
                    Map<Integer, int[]> byGlyph = new HashMap<>();
                    for (int c = 0x20; c <= 0xFFFF; c++) {
                        int[] m = (int[]) metrics.invoke(f, c);
                        if (m != null) {
                            byGlyph.putIfAbsent(m[0], new int[]{c, m[1]});
                        }
                    }
                    return byGlyph;
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            });
        }

        static float ascent(float size) {
            return OpenPdfInvoiceRenderer.REGULAR.getFontDescriptor(BaseFont.ASCENT, size);
        }

        static float descent(float size) {
            return -OpenPdfInvoiceRenderer.REGULAR.getFontDescriptor(BaseFont.DESCENT, size);
        }

        static Runs read(byte[] pdf) throws Exception {
            Runs runs = new Runs();
            PdfReader reader = new PdfReader(pdf);
            runs.pages = reader.getNumberOfPages();
            for (int page = 1; page <= runs.pages; page++) {
                Map<String, BaseFont> fonts = new HashMap<>();
                PdfDictionary fontDict = reader.getPageN(page).getAsDict(PdfName.RESOURCES).getAsDict(PdfName.FONT);
                for (PdfName key : fontDict.getKeys()) {
                    String base = fontDict.getAsDict(key).getAsName(PdfName.BASEFONT).toString();
                    fonts.put(key.toString(), base.endsWith("Bold") ? OpenPdfInvoiceRenderer.BOLD : OpenPdfInvoiceRenderer.REGULAR);
                }
                runs.parse(page, reader.getPageContent(page), fonts);
            }
            return runs;
        }

        private void parse(int page, byte[] content, Map<String, BaseFont> fonts) throws Exception {
            PdfContentParser parser = new PdfContentParser(new PRTokeniser(content));
            List<PdfObject> ops = new ArrayList<>();
            BaseFont font = null;
            float size = 0f;
            float lineX = 0f;
            float lineY = 0f;
            float x = 0f;
            float leading = 0f;
            float charSpacing = 0f;
            while (!parser.parse(ops).isEmpty()) {
                String op = ops.get(ops.size() - 1).toString();
                switch (op) {
                    case "BT" -> {
                        lineX = 0f;
                        lineY = 0f;
                        x = 0f;
                    }
                    case "Tf" -> {
                        font = fonts.get(ops.get(0).toString());
                        size = ((PdfNumber) ops.get(1)).floatValue();
                    }
                    case "Tc" -> charSpacing = ((PdfNumber) ops.get(0)).floatValue();
                    case "TL" -> leading = ((PdfNumber) ops.get(0)).floatValue();
                    case "Tm" -> {
                        lineX = ((PdfNumber) ops.get(4)).floatValue();
                        lineY = ((PdfNumber) ops.get(5)).floatValue();
                        x = lineX;
                    }
                    case "Td", "TD" -> {
                        lineX += ((PdfNumber) ops.get(0)).floatValue();
                        lineY += ((PdfNumber) ops.get(1)).floatValue();
                        if (op.equals("TD")) {
                            leading = -((PdfNumber) ops.get(1)).floatValue();
                        }
                        x = lineX;
                    }
                    case "T*" -> {
                        lineY -= leading;
                        x = lineX;
                    }
                    case "Tj", "'", "\"" -> {
                        if (!op.equals("Tj")) {
                            lineY -= leading;
                            x = lineX;
                        }
                        x = show(page, x, lineY, size, font, charSpacing, List.of(ops.get(ops.size() - 2)));
                    }
                    case "TJ" -> x = show(page, x, lineY, size, font, charSpacing, ((PdfArray) ops.get(0)).getElements());
                    default -> { }
                }
            }
        }

        private float show(int page, float x, float y, float size, BaseFont font, float charSpacing, List<PdfObject> parts) {
            float start = x;
            StringBuilder text = new StringBuilder();
            for (PdfObject part : parts) {
                if (part instanceof PdfNumber n) {
                    x -= n.floatValue() / 1000f * size;
                    continue;
                }
                byte[] bytes = ((PdfString) part).getBytes();
                for (int i = 0; i + 1 < bytes.length; i += 2) {
                    int gid = ((bytes[i] & 0xFF) << 8) | (bytes[i + 1] & 0xFF);
                    int[] g = glyphs(font).get(gid);
                    text.appendCodePoint(g == null ? '?' : g[0]);
                    x += (g == null ? 0 : g[1]) / 1000f * size + charSpacing;
                }
            }
            if (!text.isEmpty()) {
                all.add(new Run(page, start, x, y, size, font, text.toString()));
            }
            return x;
        }

        /**
         * No two runs that share horizontal space touch vertically: by the font's ascent/descent boxes (what the line
         * distance is derived from) and by the ink of the glyphs printed (getAscentPoint / getDescentPoint: the marks
         * above and below). The VOID / PREVIEW watermarks (≥ 110 pt, under the content) are left out, and so are runs of
         * blanks only (no ink: the spacing OpenPDF draws before / after a paragraph).
         */
        void assertNoTwoLinesTouch() {
            List<String> problems = new ArrayList<>();
            List<Run> text = all.stream().filter(r -> r.size < 30f && !r.text.isBlank()).toList();
            for (int i = 0; i < text.size(); i++) {
                for (int j = 0; j < text.size(); j++) {
                    Run upper = text.get(i);
                    Run lower = text.get(j);
                    if (upper.page != lower.page || upper.y - lower.y <= 0.01f
                            || Math.min(upper.x1, lower.x1) - Math.max(upper.x0, lower.x0) <= 0.5f) {
                        continue;
                    }
                    float gap = upper.y - lower.y;
                    float boxes = descent(upper.size) + ascent(lower.size);
                    if (gap < boxes - 0.01f) {
                        problems.add(String.format("font boxes overlap (gap %.2f < %.2f): \"%s\" over \"%s\" p%d", gap, boxes,
                                upper.text, lower.text, upper.page));
                    }
                    float ink = -upper.font.getDescentPoint(upper.text, upper.size)
                            + lower.font.getAscentPoint(lower.text, lower.size);
                    if (gap <= ink) {
                        problems.add(String.format("marks touch (gap %.2f <= ink %.2f): \"%s\" over \"%s\" p%d", gap, ink,
                                upper.text, lower.text, upper.page));
                    }
                }
            }
            assertThat(problems).as("lines touching").isEmpty();
        }
    }
}
