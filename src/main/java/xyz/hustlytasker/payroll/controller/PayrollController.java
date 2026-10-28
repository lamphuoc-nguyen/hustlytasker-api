package xyz.hustlytasker.payroll.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.UpdatePayoutCurrencyRequest;
import xyz.hustlytasker.payroll.dto.response.MyPayItemsResponse;
import xyz.hustlytasker.payroll.dto.response.MyPendingPayResponse;
import xyz.hustlytasker.payroll.dto.response.PayoutCurrencyResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.service.PayrollPaymentService;
import xyz.hustlytasker.payroll.service.PayrollQueryService;

import java.util.List;

/**
 * Payroll routes that are not about one period's Salary page: the caller's own pay ("My pay") and a member's payout currency.
 *
 * <p>Payroll period round A (KE-HOACH-KY-LUONG §4.5): the cycle routes {@code GET /workspaces/{ws}/payroll},
 * {@code GET …/payroll/lock}, {@code POST/DELETE …/payroll/bonus}, {@code POST …/payroll/payments} and
 * {@code DELETE …/payroll/payments/{userId}} are gone (404). Their replacements live under
 * {@code /workspaces/{ws}/payroll/periods[/{id}…]} — {@code PayrollPeriodController} (periods, Lock/Unlock, Close) and
 * {@code PayrollPeriodPayController} (Salary page, payments, discrepancies, adjustments).
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Payroll API", description = "My pay (own figures) and payout currencies")
public class PayrollController {

    private final PayrollQueryService payrollQueryService;
    private final PayrollPaymentService payrollPaymentService;
    private final RateLimitService rateLimitService;

    @GetMapping("/api/v1/users/me/payroll")
    @Operation(summary = "The caller's own recorded payments on every workspace (PAID and REVERTED), newest first, with the "
            + "period they pay")
    public ResponseEntity<ApiResponse<List<PayrollResponse>>> getMyPayrollHistory(
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(payrollQueryService.getMyPayrollHistory(userId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/payroll/me/pending")
    @Operation(summary = "My pay: the caller's OWN In progress and Approved-not-paid pay in one payroll period (default: the "
            + "newest OPEN period), Quá hạn tasks counted apart. Any member.")
    public ResponseEntity<ApiResponse<MyPendingPayResponse>> getMyPendingPay(
            @PathVariable String workspaceId,
            @RequestParam(name = "periodId", required = false) String periodId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(payrollQueryService.getMyPendingPay(userId, workspaceId, periodId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/payroll/me/items")
    @Operation(summary = "My pay, row by row (BE-SAL, D2): the caller's OWN tasks of one payroll period — In progress, Quá hạn "
            + "(not counted), Approved (live while OPEN; the caller's snapshot rows and adjustments when LOCKED/CLOSED) — each with "
            + "the caller's own pay. Same default period and guard as me/pending (any member; 1103, 1271, 1603). No user parameter")
    public ResponseEntity<ApiResponse<MyPayItemsResponse>> getMyPayItems(
            @PathVariable String workspaceId,
            @RequestParam(name = "periodId", required = false) String periodId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(payrollQueryService.getMyPayItems(userId, workspaceId, periodId)));
    }

    @PutMapping("/api/v1/workspaces/{workspaceId}/payroll/members/{targetUserId}/payout-currency")
    @Operation(summary = "V65: chọn tiền nhận lương của một thành viên trong workspace này (VND, USD, AUD, CAD, SGD, HKD, NZD, EUR, GBP, CNY)")
    public ResponseEntity<ApiResponse<PayoutCurrencyResponse>> setPayoutCurrency(
            @PathVariable String workspaceId,
            @PathVariable String targetUserId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody UpdatePayoutCurrencyRequest request
    ) {
        if (!rateLimitService.isPayrollPaymentActionAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                payrollPaymentService.setPayoutCurrency(userId, workspaceId, targetUserId, request.getCurrency())));
    }
}
