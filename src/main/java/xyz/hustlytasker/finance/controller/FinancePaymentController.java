package xyz.hustlytasker.finance.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.RecordPaymentRequest;
import xyz.hustlytasker.finance.dto.response.PaymentResponse;
import xyz.hustlytasker.finance.service.PaymentService;

import java.util.List;

/**
 * F14 cụm 4 (msg#41-55) — {@code PaymentActions}: recordPayment, deletePayment, getPaymentLedger,
 * getClientPayments. Hai action đọc cuối dùng CHUNG một service method (D8 — không có cơ sở diagram cho
 * một hình dạng khác biệt), tách route ở tầng controller vì hai cái tên khác nhau trên class diagram.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Finance · Payment API", description = "F14: ghi nhận/xoá payment, đọc sổ thanh toán của một client")
public class FinancePaymentController {

    private final PaymentService paymentService;
    private final RateLimitService rateLimitService;

    @PostMapping("/api/v1/workspaces/{workspaceId}/finance/payments")
    @Operation(summary = "msg#41-55: ghi nhận thanh toán; hoá đơn liên kết thành PAID khi tổng khoản thu ≥ số còn nợ "
            + "(totalDue), hoá đơn VOID bị từ chối (1593). QA R3 VQ-03: header Idempotency-Key (khuyến nghị, một UUID mới "
            + "cho mỗi lần bấm Record payment, giữ nguyên khi gửi lại) — cùng key + cùng nội dung trả lại đúng khoản thu đã "
            + "ghi, không ghi thêm; cùng key + nội dung khác bị từ chối (1600). Không gửi key = mỗi lần gọi là một khoản thu.")
    public ResponseEntity<ApiResponse<PaymentResponse>> recordPayment(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody RecordPaymentRequest request
    ) {
        if (!rateLimitService.isFinancePaymentRecordAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        PaymentResponse recorded;
        try {
            recorded = paymentService.recordPayment(userId, workspaceId, request, idempotencyKey);
        } catch (DataIntegrityViolationException e) {
            // QA R3 VQ-03: a twin submission with the same key won the insert (V79's unique index refused this one and its
            // transaction rolled back whole). Asking again answers with the committed winner — or 1600 if the payloads differ.
            if (idempotencyKey == null || idempotencyKey.isBlank() || !violates(e, PaymentService.IDEMPOTENCY_INDEX)) {
                throw e;
            }
            recorded = paymentService.recordPayment(userId, workspaceId, request, idempotencyKey);
        }
        return ResponseEntity.ok(ApiResponse.success(recorded));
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

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/finance/payments/{paymentId}")
    @Operation(summary = "D8 deletePayment: hard delete, tính lại trạng thái hoá đơn liên kết "
            + "(PAID → SENT khi tổng khoản thu tụt dưới số còn nợ)")
    public ResponseEntity<ApiResponse<Void>> deletePayment(
            @PathVariable String workspaceId,
            @PathVariable String paymentId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isFinancePaymentDeleteAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        paymentService.deletePayment(userId, workspaceId, paymentId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/finance/payments")
    @Operation(summary = "D8 getClientPayments: danh sách payment của một client trong workspace")
    public ResponseEntity<ApiResponse<List<PaymentResponse>>> getClientPayments(
            @PathVariable String workspaceId,
            @RequestParam Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                paymentService.getClientPayments(userId, workspaceId, clientId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/finance/payments/ledger")
    @Operation(summary = "D8 getPaymentLedger — CÙNG service method với getClientPayments (không có cơ sở " +
            "diagram cho một hình dạng riêng, xem javadoc PaymentService)")
    public ResponseEntity<ApiResponse<List<PaymentResponse>>> getPaymentLedger(
            @PathVariable String workspaceId,
            @RequestParam Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                paymentService.getClientPayments(userId, workspaceId, clientId)));
    }
}
