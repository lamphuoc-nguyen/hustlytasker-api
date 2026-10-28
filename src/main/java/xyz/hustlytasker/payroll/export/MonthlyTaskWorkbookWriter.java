package xyz.hustlytasker.payroll.export;

import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * BG5 (D-BG-11) — dựng workbook backup task theo tháng, <b>đúng hai sheet / 15 cột của hệ cũ</b>
 * ({@code api/exports/monthly-tasks-xlsx/route.ts}): khách đang mở file này bằng PivotTable/macro của họ — đổi cột là phá.
 * Thuần: không Spring, không DB, nhận dữ liệu đã định dạng sẵn (ngày giờ đã đổi sang múi VN ở service).
 *
 * <p>Round B (2026-10-13): sheet Tasks không đổi (15 cột). Bản xuất theo kỳ lương giữ đúng số hàng / vị trí hàng của Summary,
 * chỉ đổi nhãn: "Payroll Period" thay "Month (deadline)", "Payroll Period ID"/"Payroll Period Status" thay hai hàng đếm theo tháng.
 */
public final class MonthlyTaskWorkbookWriter {

    /** The zone label of an export read in Asia/Ho_Chi_Minh — the legacy "(VN)". */
    public static final String VN_LABEL = "VN";

    /** 15 header, đúng thứ tự cột A→O của hệ cũ — for an export read in Vietnam time ({@link #headers}). */
    static final List<String> HEADERS = headers(VN_LABEL);

    /**
     * V103 (deadline time zones): the 15 headers with the zone the times are written in ({@code "VN"} for Vietnam, else the
     * IANA id, e.g. {@code "Deadline (Europe/London)"}) — the requester's own zone.
     */
    static List<String> headers(String zoneLabel) {
        return List.of(
                "STT", "Task ID", "Title", "Client Path", "Project", "Assignee", "Status", "Type", "Deadline (" + zoneLabel + ")",
                "Archived", "Wage (VND)", "Price (USD)", "Value (VND)", "Created (" + zoneLabel + ")",
                "Updated (" + zoneLabel + ")");
    }

    private static final double[] WIDTHS = {8, 40, 40, 30, 24, 24, 18, 16, 22, 12, 16, 14, 16, 22, 22};
    private static final String HEADER_FILL = "111827";
    private static final String HEADER_FONT = "FFFFFF";
    private static final String NUMBER_FORMAT = "#,##0";

    private MonthlyTaskWorkbookWriter() {
    }

    /** Một hàng sheet Tasks — mọi ngày giờ đã là chuỗi VN, tiền là số. */
    public record Row(String taskId, String title, String clientPath, String projectName, String assignee,
                      String status, String type, String deadline, boolean archived,
                      BigDecimal wageVND, BigDecimal jobPriceUSD, BigDecimal valueVND,
                      String createdAt, String updatedAt) {
    }

    /**
     * Toàn bộ dữ liệu của một lượt xuất — sheet Summary dựng từ đây, không tính lại gì.
     *
     * @param month     the legacy month filter (deprecated, round B); {@code null} for a period / whole-workspace export
     * @param period    round B: the payroll period exported; {@code null} for a month export or the whole workspace
     * @param brandName OC F1 (BG6, D-OC-6): tên agency khi được white-label ⇒ tiêu đề + metadata không còn HustlyTasker;
     *                  {@code null} ⇒ file y như trước
     */
    public record Export(String workspaceName, String workspaceId, String profileId, YearMonth month, Period period,
                         String filterBasis, String exportedAt, String exportedBy,
                         int matchedByDeadline, int matchedByCreatedAt, List<Row> rows, String brandName,
                         String zoneLabel) {

        /** An export read in Vietnam time (the legacy shape). */
        public Export(String workspaceName, String workspaceId, String profileId, YearMonth month, Period period,
                      String filterBasis, String exportedAt, String exportedBy,
                      int matchedByDeadline, int matchedByCreatedAt, List<Row> rows, String brandName) {
            this(workspaceName, workspaceId, profileId, month, period, filterBasis, exportedAt, exportedBy, matchedByDeadline,
                    matchedByCreatedAt, rows, brandName, VN_LABEL);
        }

        /** Round B: the exported payroll period ({@code status} = {@code OPEN|LOCKED|CLOSED}). */
        public record Period(String id, String name, String status) {
        }
    }

    public static void write(Export export, OutputStream out) throws IOException {
        // Metadata (docProps/app.xml) — trung tính khi white-label, không mang tên agency vào một trường "ứng dụng".
        Workbook workbook = new Workbook(out, export.brandName() == null ? "HustlyTasker" : "Monthly Task Backup", "1.0");
        writeTasks(workbook.newWorksheet("Tasks"), export.rows(),
                headers(export.zoneLabel() == null ? VN_LABEL : export.zoneLabel()));
        writeSummary(workbook.newWorksheet("Summary"), export);
        workbook.finish();
    }

    private static void writeTasks(Worksheet sheet, List<Row> rows, List<String> headers) {
        for (int c = 0; c < headers.size(); c++) {
            sheet.value(0, c, headers.get(c));
            sheet.width(c, WIDTHS[c]);
        }
        sheet.range(0, 0, 0, HEADERS.size() - 1).style().bold().fontColor(HEADER_FONT).fillColor(HEADER_FILL).set();
        sheet.freezePane(0, 1);
        sheet.setAutoFilter(0, 0, Math.max(0, rows.size()), HEADERS.size() - 1);

        int r = 1;
        for (Row row : rows) {
            sheet.value(r, 0, r);
            sheet.value(r, 1, row.taskId());
            sheet.value(r, 2, row.title());
            sheet.value(r, 3, row.clientPath());
            sheet.value(r, 4, row.projectName());
            sheet.value(r, 5, row.assignee());
            sheet.value(r, 6, row.status());
            sheet.value(r, 7, row.type());
            sheet.value(r, 8, row.deadline());
            sheet.value(r, 9, row.archived() ? "YES" : "NO");
            sheet.value(r, 10, nz(row.wageVND()));
            sheet.value(r, 11, nz(row.jobPriceUSD()));
            sheet.value(r, 12, nz(row.valueVND()));
            sheet.value(r, 13, row.createdAt());
            sheet.value(r, 14, row.updatedAt());
            r++;
        }
        if (!rows.isEmpty()) {
            // Cột K/L/M của hệ cũ: numFmt '#,##0'.
            sheet.range(1, 10, rows.size(), 12).style().format(NUMBER_FORMAT).set();
        }
    }

    private static void writeSummary(Worksheet sheet, Export e) {
        List<Row> rows = e.rows();
        long archived = rows.stream().filter(Row::archived).count();
        BigDecimal totalWage = rows.stream().map(r -> nz(r.wageVND())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalUsd = rows.stream().map(r -> nz(r.jobPriceUSD())).reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<String, Integer> statusCounts = new LinkedHashMap<>();
        rows.stream().map(Row::status).forEach(s -> statusCounts.merge(s == null ? "" : s, 1, Integer::sum));

        boolean monthly = e.month() != null;
        int r = 0;
        sheet.value(r, 0, (e.brandName() == null ? "HUSTLYTASKER" : e.brandName())
                + (monthly ? " - MONTHLY TASK BACKUP" : " - TASK BACKUP"));
        sheet.style(r, 0).bold().fontSize(14).set();
        r += 2;
        r = kv(sheet, r, "Workspace", e.workspaceName());
        r = kv(sheet, r, "Workspace ID", e.workspaceId());
        r = kv(sheet, r, "Profile ID", e.profileId());
        // Round B: a period export keeps the SAME rows in the same places — row 4 names the period instead of the month, and
        // rows 9/10 carry its id/status instead of the month's match counts (meaningless without a month).
        if (monthly) {
            r = kv(sheet, r, "Month (deadline)", e.month().toString());
        } else {
            r = kv(sheet, r, "Payroll Period", e.period() == null ? "Whole workspace" : e.period().name());
        }
        r = kv(sheet, r, "Filter Basis", e.filterBasis());
        r = kv(sheet, r, "Exported At (" + (e.zoneLabel() == null ? VN_LABEL : e.zoneLabel()) + ")", e.exportedAt());
        r = kv(sheet, r, "Exported By", e.exportedBy());
        r = kv(sheet, r, "Total Tasks", rows.size());
        if (monthly) {
            r = kv(sheet, r, "Matched by Deadline", e.matchedByDeadline());
            r = kv(sheet, r, "Matched by CreatedAt", e.matchedByCreatedAt());
        } else {
            r = kv(sheet, r, "Payroll Period ID", e.period() == null ? "" : e.period().id());
            r = kv(sheet, r, "Payroll Period Status", e.period() == null ? "" : e.period().status());
        }
        r = kv(sheet, r, "Archived Tasks", archived);
        r = kv(sheet, r, "Active Tasks", rows.size() - archived);
        r = kv(sheet, r, "Total Wage VND", totalWage);
        r = kv(sheet, r, "Total Price USD", totalUsd);
        r++;
        sheet.value(r, 0, "Status");
        sheet.value(r, 1, "Count");
        sheet.range(r, 0, r, 1).style().bold().set();
        r++;
        List<Map.Entry<String, Integer>> sorted = statusCounts.entrySet().stream()
                .sorted((a, b) -> b.getValue().compareTo(a.getValue())).toList();
        for (Map.Entry<String, Integer> entry : sorted) {
            sheet.value(r, 0, entry.getKey());
            sheet.value(r, 1, entry.getValue());
            r++;
        }
        sheet.width(0, 28);
        sheet.width(1, 26);
    }

    private static int kv(Worksheet sheet, int r, String key, Object value) {
        sheet.value(r, 0, key);
        if (value instanceof Number n) {
            sheet.value(r, 1, n);
        } else {
            sheet.value(r, 1, value == null ? "" : value.toString());
        }
        return r + 1;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
