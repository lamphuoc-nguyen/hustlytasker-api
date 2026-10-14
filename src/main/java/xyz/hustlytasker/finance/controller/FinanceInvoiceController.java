package xyz.hustlytasker.finance.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.finance.dto.request.GenerateInvoicePdfRequest;
import xyz.hustlytasker.finance.dto.response.InvoicePreviewResponse;
import xyz.hustlytasker.finance.dto.response.InvoiceResponse;
import xyz.hustlytasker.finance.dto.response.UnbilledTaskResponse;
import xyz.hustlytasker.finance.service.InvoicePdfService;
import xyz.hustlytasker.finance.service.InvoiceService;

import java.util.List;

/**
 * F14 Giai đoạn C — {@code InvoiceActions} (class diagram): getUnbilledTasks, calculateInvoicePreview,
 * createInvoiceRecord, getClientInvoices, voidInvoice, cộng route PDF độc lập (§2 checklist:
 * {@code ApiInvoicesGenerate.POST} không nhận {@code workspaceId} qua path).
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Finance · Invoice API", description = "F14: gom task chưa bill, phát hành/huỷ hoá đơn, render PDF")
public class FinanceInvoiceController {

    private final InvoiceService invoiceService;
    private final InvoicePdfService invoicePdfService;
    private final RateLimitService rateLimitService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/finance/unbilled-tasks")
    @Operation(summary = "msg#2-10: gom task chưa bill trên toàn client family (root + sub-client); "
            + "periodId tuỳ chọn (round B): không có hoặc 'all' = mọi kỳ, 'none' = task chưa có kỳ, id = một kỳ của workspace (1603)")
    public ResponseEntity<ApiResponse<List<UnbilledTaskResponse>>> getUnbilledTasks(
            @PathVariable String workspaceId,
            @RequestParam Integer clientId,
            @RequestParam(required = false) String periodId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                invoiceService.getUnbilledTasks(userId, workspaceId, clientId, periodId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/finance/invoice-preview")
    @Operation(summary = "D8 calculateInvoicePreview: đọc-only, cùng công thức createInvoiceRecord sẽ commit")
    public ResponseEntity<ApiResponse<InvoicePreviewResponse>> calculateInvoicePreview(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateInvoiceRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                invoiceService.calculateInvoicePreview(userId, workspaceId, request)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/finance/invoices")
    @Operation(summary = "msg#14-30: tạo Invoice + InvoiceItem, claim task, trừ cọc, gửi email")
    public ResponseEntity<ApiResponse<InvoiceResponse>> createInvoiceRecord(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateInvoiceRequest request
    ) {
        if (!rateLimitService.isFinanceInvoiceCreateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                invoiceService.createInvoiceRecord(userId, workspaceId, request)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/finance/invoices")
    @Operation(summary = "D8 getClientInvoices: danh sách hoá đơn của một client trong workspace; periodId tuỳ chọn "
            + "(round B, như unbilled-tasks)")
    public ResponseEntity<ApiResponse<List<InvoiceResponse>>> getClientInvoices(
            @PathVariable String workspaceId,
            @RequestParam Integer clientId,
            @RequestParam(required = false) String periodId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                invoiceService.getClientInvoices(userId, workspaceId, clientId, periodId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/finance/invoices/{invoiceId}/void")
    @Operation(summary = "D8 voidInvoice, xây từ state diagram §4: đảo ngược task + hoàn cọc dưới advisory lock; "
            + "từ chối hoá đơn đã PAID hoặc còn khoản thu (1211)")
    public ResponseEntity<ApiResponse<InvoiceResponse>> voidInvoice(
            @PathVariable String workspaceId,
            @PathVariable String invoiceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isFinanceInvoiceVoidAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                invoiceService.voidInvoice(userId, workspaceId, invoiceId)));
    }

    @PostMapping("/api/v1/finance/invoices/generate-pdf")
    @Operation(summary = "msg#31-40: render PDF từ một pdfPayload gửi thẳng lên, không đọc Invoice nào. " +
            "workspaceId nằm trong body, không phải path — đúng hình dạng route Next.js gốc (§2 checklist)")
    public ResponseEntity<byte[]> generateInvoicePDF(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody GenerateInvoicePdfRequest request
    ) {
        if (!rateLimitService.isFinancePdfGenerateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        byte[] pdf = invoicePdfService.generateInvoicePDF(userId, request);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(pdf);
    }
}
