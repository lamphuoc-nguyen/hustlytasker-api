package xyz.hustlytasker.payroll.export;

import org.dhatim.fastexcel.reader.Cell;
import org.dhatim.fastexcel.reader.CellType;
import org.dhatim.fastexcel.reader.ReadableWorkbook;
import org.dhatim.fastexcel.reader.Row;
import org.dhatim.fastexcel.reader.Sheet;
import org.junit.jupiter.api.Test;
import xyz.hustlytasker.payroll.export.MonthlyTaskWorkbookWriter.Export;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BG5 (D-BG-11) — file đọc lại được và giữ ĐÚNG 15 cột / hai sheet của hệ cũ. Đọc bằng {@code fastexcel-reader} (test scope)
 * chứ không soi XML: thứ khách mở là bảng tính, không phải zip.
 */
class MonthlyTaskWorkbookWriterTest {

    private static final List<String> LEGACY_HEADERS = List.of(
            "STT", "Task ID", "Title", "Client Path", "Project", "Assignee", "Status", "Type", "Deadline (VN)",
            "Archived", "Wage (VND)", "Price (USD)", "Value (VND)", "Created (VN)", "Updated (VN)");

    @Test
    void tasksSheetKeepsTheFifteenLegacyColumnsInOrderAndTheRowValues() throws Exception {
        Export export = export(List.of(
                new MonthlyTaskWorkbookWriter.Row("t-1", "Cắt teaser", "ACME --> ACME Retail", "Q4 launch",
                        "an (An Nguyễn)", "Hoàn tất", "Short form", "05/09/2026 17:00", false,
                        new BigDecimal("1500000"), new BigDecimal("60"), new BigDecimal("1518000"),
                        "01/09/2026 09:00", "05/09/2026 17:05"),
                new MonthlyTaskWorkbookWriter.Row("t-2", "Màu", "Solo", "", "", "Đã huỷ", "Long form", "", true,
                        null, null, null, "02/09/2026 09:00", "")));

        List<Row> rows = read(export, "Tasks");

        assertEquals(LEGACY_HEADERS, cells(rows.get(0), 15), "đúng 15 header, đúng thứ tự A→O");
        Row first = rows.get(1);
        assertEquals("1", num(first, 0));
        assertEquals("t-1", str(first, 1));
        assertEquals("ACME --> ACME Retail", str(first, 3), "Client Path 'cha --> con'");
        assertEquals("an (An Nguyễn)", str(first, 5));
        assertEquals("NO", str(first, 9));
        assertEquals("1500000", num(first, 10));
        assertEquals("60", num(first, 11));
        Row second = rows.get(2);
        assertEquals("YES", str(second, 9), "archived ⇒ YES");
        assertEquals("0", num(second, 10), "tiền null ⇒ 0 như toSafeNumber của hệ cũ");
        assertEquals(3, rows.size());
    }

    @Test
    void summarySheetReportsTheFilterBasisAndTotalsWithoutRecomputingAnything() throws Exception {
        Export export = export(List.of(
                new MonthlyTaskWorkbookWriter.Row("t-1", "A", "", "", "", "Hoàn tất", "Short form", "", false,
                        new BigDecimal("100"), new BigDecimal("4"), BigDecimal.ZERO, "", ""),
                new MonthlyTaskWorkbookWriter.Row("t-2", "B", "", "", "", "Hoàn tất", "Short form", "", true,
                        new BigDecimal("250"), new BigDecimal("6"), BigDecimal.ZERO, "", ""),
                new MonthlyTaskWorkbookWriter.Row("t-3", "C", "", "", "", "Đã huỷ", "Short form", "", false,
                        null, null, null, "", "")));

        List<Row> rows = read(export, "Summary");

        assertEquals("HUSTLYTASKER - MONTHLY TASK BACKUP", str(rows.get(0), 0));
        assertEquals("workspace-fallback", valueOf(rows, "Filter Basis"), "BG-11: người đọc phải biết mình cầm gì");
        assertEquals("2026-09", valueOf(rows, "Month (deadline)"));
        assertEquals("3", valueOf(rows, "Total Tasks"));
        assertEquals("1", valueOf(rows, "Archived Tasks"));
        assertEquals("2", valueOf(rows, "Active Tasks"));
        assertEquals("350", valueOf(rows, "Total Wage VND"));
        assertEquals("10", valueOf(rows, "Total Price USD"));
        assertEquals("2", valueOf(rows, "Hoàn tất"), "đếm theo status, nhiều nhất trước");
        assertEquals("1", valueOf(rows, "Đã huỷ"));
    }

    /**
     * Round B (kb-analytics, 2026-10-13): a payroll-period export keeps the Summary's rows in the same places — the period's
     * name where the month was, its id/status where the month's match counts were — and the Tasks sheet's 15 columns.
     */
    @Test
    void aPeriodExportNamesThePeriodInTheSameSummaryRowsAndKeepsTheFifteenColumns() throws Exception {
        List<MonthlyTaskWorkbookWriter.Row> taskRows = List.of(new MonthlyTaskWorkbookWriter.Row("t-1", "A", "", "", "",
                "Hoàn tất", "Short form", "", false, new BigDecimal("100"), null, new BigDecimal("100"), "", ""));
        Export monthly = export(taskRows);
        Export period = new Export("Velox", "ws-1", "profile-1", null,
                new Export.Period("p-oct", "October 2026", "LOCKED"), "payroll-period", "15/10/2026 10:40", "owner", 0, 0,
                taskRows, null);

        List<Row> summary = read(period, "Summary");
        assertEquals("HUSTLYTASKER - TASK BACKUP", str(summary.get(0), 0));
        assertEquals("October 2026", valueOf(summary, "Payroll Period"));
        assertEquals("payroll-period", valueOf(summary, "Filter Basis"));
        assertEquals("p-oct", valueOf(summary, "Payroll Period ID"));
        assertEquals("LOCKED", valueOf(summary, "Payroll Period Status"));
        assertEquals("1", valueOf(summary, "Total Tasks"));
        assertEquals(read(monthly, "Summary").size(), summary.size(), "same number of Summary rows as a month export");
        List<Row> monthlySummary = read(monthly, "Summary");
        for (int i = 1; i < summary.size(); i++) { // row 0 is the title ("… - TASK BACKUP" vs "… - MONTHLY TASK BACKUP")
            String key = str(summary.get(i), 0);
            String monthlyKey = str(monthlySummary.get(i), 0);
            if (!key.equals(monthlyKey)) {
                assertTrue(java.util.Set.of("Payroll Period", "Payroll Period ID", "Payroll Period Status").contains(key),
                        "row " + i + ": only the month rows change label (" + monthlyKey + " -> " + key + ")");
            }
        }
        assertEquals(LEGACY_HEADERS, cells(read(period, "Tasks").get(0), 15));

        Export whole = new Export("Velox", "ws-1", "profile-1", null, null, "workspace", "15/10/2026 10:40", "owner", 0, 0,
                taskRows, null);
        List<Row> wholeSummary = read(whole, "Summary");
        assertEquals("Whole workspace", valueOf(wholeSummary, "Payroll Period"));
        assertEquals("workspace", valueOf(wholeSummary, "Filter Basis"));
        assertEquals(summary.size(), wholeSummary.size());
    }

    @Test
    void anEmptyMonthStillProducesBothSheets() throws Exception {
        Export export = export(List.of());

        assertEquals(1, read(export, "Tasks").size(), "chỉ hàng header");
        assertEquals("0", valueOf(read(export, "Summary"), "Total Tasks"));
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    private static Export export(List<MonthlyTaskWorkbookWriter.Row> rows) {
        return new Export("Tháng 9/2026", "ws-1", "profile-1", YearMonth.of(2026, 9), null, "workspace-fallback",
                "15/09/2026 10:40", "owner", 0, 0, rows, null);
    }

    private static List<Row> read(Export export, String sheetName) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MonthlyTaskWorkbookWriter.write(export, out);
        try (ReadableWorkbook wb = new ReadableWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            Sheet sheet = wb.findSheet(sheetName).orElseThrow();
            return sheet.read();
        }
    }

    private static List<String> cells(Row row, int count) {
        return java.util.stream.IntStream.range(0, count).mapToObj(i -> str(row, i)).toList();
    }

    private static String str(Row row, int col) {
        return row.getCellAsString(col).orElse("");
    }

    private static String num(Row row, int col) {
        Optional<BigDecimal> n = row.getCellAsNumber(col);
        assertTrue(n.isPresent(), "ô " + col + " phải là số");
        return n.get().stripTrailingZeros().toPlainString();
    }

    /** Sheet Summary là các cặp khoá/giá trị ở cột A/B. */
    private static String valueOf(List<Row> rows, String key) {
        for (Row row : rows) {
            if (key.equals(str(row, 0))) {
                Cell cell = row.getCell(1);
                if (cell != null && cell.getType() == CellType.NUMBER) {
                    return cell.asNumber().stripTrailingZeros().toPlainString();
                }
                return str(row, 1);
            }
        }
        throw new AssertionError("Không thấy khoá " + key + " ở sheet Summary");
    }
}
