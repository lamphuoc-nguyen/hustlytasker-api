package xyz.hustlytasker.payroll.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.export.MonthlyTaskExportService;
import xyz.hustlytasker.payroll.export.MonthlyTaskExportService.ExportFile;

import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;

/**
 * BG5 (D-BG-9, D-BG-12) — {@code GET /api/v1/workspaces/{workspaceId}/tasks/export/monthly.xlsx?periodId=…} (round B; the
 * legacy {@code ?month=YYYY-MM} stays one release). Trả file, không bọc {@code ApiResponse} (khuôn
 * {@code FinanceInvoiceController.generateInvoicePDF}). Guard nằm trong service; ở đây chỉ rate limit và parse tham số.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Payroll API", description = "BG5: xuất XLSX backup task theo tháng (PAYROLL_EXPORT)")
public class TaskExportController {

    static final MediaType XLSX = MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final MonthlyTaskExportService exportService;
    private final RateLimitService rateLimitService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/tasks/export/monthly.xlsx")
    @Operation(summary = "Hệ cũ GET /api/exports/monthly-tasks-xlsx — workspace ADMIN + gói có PAYROLL_EXPORT. Round B: "
            + "periodId (mọi task của kỳ lương đó; thiếu ⇒ kỳ OPEN mới nhất, rồi LOCKED/CLOSED mới nhất, workspace chưa có kỳ "
            + "⇒ toàn bộ workspace; periodId=all ⇒ toàn bộ; kỳ của workspace khác ⇒ 1603). month=YYYY-MM (luật tháng cũ) còn nhận "
            + "một bản phát hành, không đi cùng periodId (400)")
    public ResponseEntity<byte[]> exportMonthlyTasks(
            @PathVariable String workspaceId,
            @RequestParam(required = false) String periodId,
            @RequestParam(required = false) String month,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isTaskExportAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        YearMonth target = null;
        if (month != null && !month.isBlank()) {
            try {
                target = YearMonth.parse(month.trim());
            } catch (DateTimeParseException e) {
                throw new AppException(ErrorCode.BAD_REQUEST);
            }
        }
        ExportFile file = exportService.exportMonthlyTasks(userId, workspaceId, periodId, target);
        return ResponseEntity.ok()
                .contentType(XLSX)
                // filename + filename* (RFC 5987) — tên workspace tiếng Việt vẫn đúng trên mọi trình duyệt.
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(file.fileName(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(file.bytes());
    }
}
