package xyz.hustlytasker.payroll.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.CreatePayrollAdjustmentRequest;
import xyz.hustlytasker.payroll.dto.request.RecordPayrollPaymentRequest;
import xyz.hustlytasker.payroll.dto.request.RevertPayrollPaymentRequest;
import xyz.hustlytasker.payroll.dto.response.PayrollDiscrepanciesResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodDetailResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodItemResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodRankingResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.service.PayrollAdjustmentService;
import xyz.hustlytasker.payroll.service.PayrollPaymentService;
import xyz.hustlytasker.payroll.service.PayrollQueryService;
import xyz.hustlytasker.payroll.service.PayrollRankingService;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.5) — the money of one period: its Salary page, Record/Revert payment,
 * "Changes after lock" and adjustments. Reads: Profile ADMIN (generic 1103 otherwise). Writes: workspace ADMIN + Profile ADMIN
 * + plan write allowed + {@code PAYROLL_FULL}, rate-limited like the old payment actions. An unknown period, or one of another
 * workspace, is 1603. Periods themselves (list, create, rename, delete, Lock/Unlock, Close) are {@code PayrollPeriodController}.
 *
 * <p>Round E (owner decision 2026-10-14): {@code GET …/ranking} — the period's "Monthly rank" ({@code MonthlyRank} rows written
 * at Lock, with the period's bonuses) for the web's analytics area; same read rule as the Salary page. Round E2: ranked by
 * money in every period; adjustments counted only when the workspace setting says so (Agency settings › General › Payroll).
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Payroll period pay API", description = "Salary page of a payroll period, payments, discrepancies, adjustments")
public class PayrollPeriodPayController {

    private static final String BASE = "/api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}";

    private final PayrollQueryService payrollQueryService;
    private final PayrollPaymentService payrollPaymentService;
    private final PayrollAdjustmentService payrollAdjustmentService;
    private final PayrollRankingService payrollRankingService;
    private final RateLimitService rateLimitService;

    @GetMapping(BASE)
    @Operation(summary = "Salary page of one period: per editor base (live when OPEN, snapshot when LOCKED/CLOSED), "
            + "bonus, total, payment, breakdown by Brand › Project › Sub-folder, unpaid reasons; plus tasks without a period")
    public ResponseEntity<ApiResponse<PayrollPeriodDetailResponse>> getPeriod(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(payrollQueryService.getPeriodDetail(userId, workspaceId, periodId)));
    }

    @GetMapping(BASE + "/ranking")
    @Operation(summary = "Monthly rank of one period (Reports > Monthly rank): every period, old-app ones included, ranked "
            + "by money — snapshot task pay, plus the editor's adjustments of the period when the workspace setting "
            + "monthlyRankCountsAdjustments is on (adjustmentsCounted; off by default; editors with adjustments only are then "
            + "listed too) — then more tasks, then userId (the bonus calculation's order). Bonus = the one given at Lock "
            + "(tier, percent, amount), never recomputed; total = base + counted adjustments + bonus. OPEN period: no rows, "
            + "rankingAvailable=false. Same read rule as the Salary page (1103, 1109, 1271, 1603)")
    public ResponseEntity<ApiResponse<PayrollPeriodRankingResponse>> getRanking(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(payrollRankingService.getRanking(userId, workspaceId, periodId)));
    }

    @PostMapping(BASE + "/payments")
    @Operation(summary = "Record payment (Q1=B, Q4=B): base computed by the server from the snapshot, optional override with "
            + "a reason (1607), bonus of the Lock, payout converted at today's rate. Period LOCKED or CLOSED (1355).")
    public ResponseEntity<ApiResponse<PayrollResponse>> recordPayment(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody RecordPayrollPaymentRequest request
    ) {
        requirePaymentActionAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(
                payrollPaymentService.recordPayment(userId, workspaceId, periodId, request)));
    }

    @DeleteMapping(BASE + "/payments/{targetUserId}")
    @Operation(summary = "Revert payment (Q5=A): the PAID row stays, marked REVERTED with who, when and the reason")
    public ResponseEntity<ApiResponse<PayrollResponse>> revertPayment(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @PathVariable String targetUserId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody RevertPayrollPaymentRequest request
    ) {
        requirePaymentActionAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(
                payrollPaymentService.revertPayment(userId, workspaceId, periodId, targetUserId, request.getReason())));
    }

    @GetMapping(BASE + "/discrepancies")
    @Operation(summary = "Changes after lock (Q2=A): snapshotted tasks whose live task changed — value, status, assignee, "
            + "deleted — with the adjustment already made for each")
    public ResponseEntity<ApiResponse<PayrollDiscrepanciesResponse>> getDiscrepancies(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(payrollQueryService.getDiscrepancies(userId, workspaceId, periodId)));
    }

    @PostMapping(BASE + "/adjustments")
    @Operation(summary = "Add an adjustment (amount + reason) to an OPEN period (1604); at most one per source item (1594)")
    public ResponseEntity<ApiResponse<PayrollPeriodItemResponse>> createAdjustment(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreatePayrollAdjustmentRequest request
    ) {
        requirePaymentActionAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(
                payrollAdjustmentService.createAdjustment(userId, workspaceId, periodId, request)));
    }

    @DeleteMapping(BASE + "/adjustments/{itemId}")
    @Operation(summary = "Remove an adjustment while its period is still OPEN (1604)")
    public ResponseEntity<ApiResponse<Void>> deleteAdjustment(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @PathVariable String itemId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        requirePaymentActionAllowed(userId);
        payrollAdjustmentService.deleteAdjustment(userId, workspaceId, periodId, itemId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    private void requirePaymentActionAllowed(String userId) {
        if (!rateLimitService.isPayrollPaymentActionAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }
}
