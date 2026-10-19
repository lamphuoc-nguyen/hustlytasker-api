package xyz.hustlytasker.finance.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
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

    @PostMapping("/api/v1/workspaces/{workspaceId}/finance/invoice-preview/pdf")
    @Operation(summary = "Invoice editor (V99): bản PDF xem trước của tờ hoá đơn đang soạn — cùng kiểm tra và cùng con số với "
            + "invoice-preview, in như hoá đơn khách sẽ nhận, đóng dấu PREVIEW; không ghi gì")
    public ResponseEntity<byte[]> previewInvoicePdf(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateInvoiceRequest request
    ) {
        if (!rateLimitService.isFinancePdfGenerateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        byte[] pdf = invoicePdfService.renderPreview(invoiceService.previewPdfData(userId, workspaceId, request));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(pdf);
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/finance/invoices")
    @Operation(summary = "msg#14-30: tạo Invoice + InvoiceItem, claim task, trừ cọc, gửi email. Invoice editor (V99): "
            + "header Idempotency-Key (khuyến nghị, một UUID mới cho mỗi lần bấm Create, giữ nguyên khi gửi lại) — cùng key + "
            + "cùng nội dung trả lại đúng hoá đơn đã tạo, không tạo thêm; cùng key + nội dung khác bị từ chối (1634)")
    public ResponseEntity<ApiResponse<InvoiceResponse>> createInvoiceRecord(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateInvoiceRequest request
    ) {
        if (!rateLimitService.isFinanceInvoiceCreateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        InvoiceResponse created;
        try {
            created = invoiceService.createInvoiceRecord(userId, workspaceId, request, idempotencyKey);
        } catch (DataIntegrityViolationException e) {
            // V99: a twin submission with the same key won the insert (a unique index refused this one and its transaction
            // rolled back whole: no task claimed, no deposit taken). Asking again answers with the committed winner — or 1634
            // if the bodies differ. Same pattern as Record payment (QA R3 VQ-03). Final review 2026-10-19: the twin may be
            // refused by the custom-number index first (it is checked before the key index), so that one is asked again too;
            // a number really taken by another invoice is 1629 on the second call (the service's pre-check).
            if (!keyed(idempotencyKey)
                    || !(violates(e, InvoiceService.IDEMPOTENCY_INDEX) || violates(e, InvoiceService.NUMBER_INDEX))) {
                throw e;
            }
            created = invoiceService.createInvoiceRecord(userId, workspaceId, request, idempotencyKey);
        } catch (AppException e) {
            // Final review 2026-10-19: the twin committed after this call looked its key up but before its pre-checks ran — so
            // they see the twin's work (its number 1629, its tasks 1204, a lost claim 1205) instead of the key. This call wrote
            // nothing (its transaction rolled back); asking once more replays the twin, or fails again with the same code
            // when the conflict is real.
            if (!keyed(idempotencyKey) || !RETRY_WITH_KEY.contains(e.getErrorCode())) {
                throw e;
            }
            created = invoiceService.createInvoiceRecord(userId, workspaceId, request, idempotencyKey);
        }
        return ResponseEntity.ok(ApiResponse.success(created));
    }

    /** The errors a keyed create may get from its own twin committing meanwhile — asked once more (see above). */
    private static final java.util.Set<ErrorCode> RETRY_WITH_KEY = java.util.EnumSet.of(
            ErrorCode.FINANCE_INVOICE_NUMBER_TAKEN, ErrorCode.FINANCE_TASK_ALREADY_INVOICED,
            ErrorCode.FINANCE_CONCURRENT_INVOICE);

    private static boolean keyed(String idempotencyKey) {
        return idempotencyKey != null && !idempotencyKey.isBlank();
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

    /** True when {@code e} was raised by the named unique index (the message chain carries the constraint name). */
    private static boolean violates(Throwable e, String indexName) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains(indexName)) {
                return true;
            }
        }
        return false;
    }
}
