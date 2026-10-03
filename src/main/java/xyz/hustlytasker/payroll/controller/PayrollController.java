package xyz.hustlytasker.payroll.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.ConfirmPaymentRequest;
import xyz.hustlytasker.payroll.dto.request.UpdatePayoutCurrencyRequest;
import xyz.hustlytasker.payroll.dto.response.MonthlyBonusResponse;
import xyz.hustlytasker.payroll.dto.response.PayoutCurrencyResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollDataResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollLockStatusResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.service.PayrollBonusService;
import xyz.hustlytasker.payroll.service.PayrollPaymentService;
import xyz.hustlytasker.payroll.service.PayrollQueryService;

import java.util.List;

@RestController
@RequiredArgsConstructor
@Tag(name = "Payroll API", description = "F13: chốt lương — tính thưởng, khoá sổ, xác nhận/hoàn tác chi trả")
public class PayrollController {

    private final PayrollQueryService payrollQueryService;
    private final PayrollBonusService payrollBonusService;
    private final PayrollPaymentService payrollPaymentService;
    private final RateLimitService rateLimitService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/payroll")
    @Operation(summary = "Cluster 1 msg#1-7: đọc gộp payroll của cycle hiện tại của workspace " +
            "(editor + doanh thu + rank + bonus + payment), guard profile-ADMIN (D9)")
    public ResponseEntity<ApiResponse<PayrollDataResponse>> getPayrollData(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(payrollQueryService.getPayrollData(userId, workspaceId)));
    }

    @GetMapping("/api/v1/users/me/payroll")
    @Operation(summary = "Các khoản lương đã xác nhận chi cho CHÍNH người gọi, mọi workspace, mới nhất trước")
    public ResponseEntity<ApiResponse<List<PayrollResponse>>> getMyPayrollHistory(
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(payrollQueryService.getMyPayrollHistory(userId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/payroll/lock")
    @Operation(summary = "BonusActions.getPayrollLockStatus — trạng thái khoá sổ của cycle hiện tại")
    public ResponseEntity<ApiResponse<PayrollLockStatusResponse>> getPayrollLockStatus(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(payrollBonusService.getLockStatus(userId, workspaceId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/payroll/bonus")
    @Operation(summary = "Cluster 2 msg#8-29: tính thưởng top-N + khoá sổ cycle hiện tại (yêu cầu workspace ADMIN + Profile ADMIN — AF B2/N46)")
    public ResponseEntity<ApiResponse<List<MonthlyBonusResponse>>> calculateMonthlyBonus(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isPayrollBonusCalculateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(payrollBonusService.calculate(userId, workspaceId)));
    }

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/payroll/bonus")
    @Operation(summary = "Cluster 5 msg#48-54: hoàn tác bonus, đồng thời MỞ khoá sổ (xoá PayrollLock) — bị chặn khi cycle còn payment")
    public ResponseEntity<ApiResponse<Void>> revertMonthlyBonus(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isPayrollBonusRevertAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        payrollBonusService.revert(userId, workspaceId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/payroll/payments")
    @Operation(summary = "Cluster 3 msg#30-40: xác nhận đã chi cho một editor trong cycle hiện tại — chỉ khi cycle đã khoá, bonus phải khớp số đã tính")
    public ResponseEntity<ApiResponse<PayrollResponse>> confirmPayment(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ConfirmPaymentRequest request
    ) {
        if (!rateLimitService.isPayrollPaymentActionAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(payrollPaymentService.confirm(userId, workspaceId, request)));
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

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/payroll/payments/{targetUserId}")
    @Operation(summary = "Cluster 4 msg#41-47: hoàn tác một payment đã xác nhận (hard delete) — khoá hay chưa đều được")
    public ResponseEntity<ApiResponse<Void>> revertPayment(
            @PathVariable String workspaceId,
            @PathVariable String targetUserId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isPayrollPaymentActionAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        payrollPaymentService.revert(userId, workspaceId, targetUserId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
