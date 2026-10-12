package xyz.hustlytasker.payroll.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.ClosePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.request.CreatePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.request.RenamePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.response.ClosePayrollPeriodResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodListResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodLockResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodResponse;
import xyz.hustlytasker.payroll.service.PayrollBonusService;
import xyz.hustlytasker.payroll.service.PayrollPeriodService;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.5) — the period lifecycle: list / create / rename / delete, Lock and Unlock
 * ("Calculate bonuses" / "Revert bonuses"), Close. The period's Salary table, payments, discrepancies and adjustments are
 * served by the payment/query controller. API contract: {@code QA-OUTPUT/fix-evidence/ka-api-contract.md}.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Payroll Period API", description = "Payroll periods of a workspace: OPEN → LOCKED (snapshot + bonuses) → CLOSED")
public class PayrollPeriodController {

    private final PayrollPeriodService payrollPeriodService;
    private final PayrollBonusService payrollBonusService;
    private final RateLimitService rateLimitService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/payroll/periods")
    @Operation(summary = "Periods of the workspace, newest first, with quick totals (any member; money only for workspace ADMIN), "
            + "the default period of new tasks and the suggested name of a new period")
    public ResponseEntity<ApiResponse<PayrollPeriodListResponse>> listPeriods(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(payrollPeriodService.listPeriods(userId, workspaceId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/payroll/periods")
    @Operation(summary = "New OPEN period {name?} — blank name = suggested name; 1606 when the name is taken (ignoring case)")
    public ResponseEntity<ApiResponse<PayrollPeriodResponse>> createPeriod(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody(required = false) CreatePayrollPeriodRequest request
    ) {
        requirePeriodWriteAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(payrollPeriodService.createPeriod(userId, workspaceId,
                request != null ? request : new CreatePayrollPeriodRequest())));
    }

    @PatchMapping("/api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}")
    @Operation(summary = "Rename a period {name} (any status — the name is only a label); 1603, 1606")
    public ResponseEntity<ApiResponse<PayrollPeriodResponse>> renamePeriod(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody RenamePayrollPeriodRequest request
    ) {
        requirePeriodWriteAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(payrollPeriodService.renamePeriod(userId, workspaceId, periodId, request)));
    }

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}")
    @Operation(summary = "Delete an OPEN period without tasks or payroll rows (1609 otherwise); 1603")
    public ResponseEntity<ApiResponse<Void>> deletePeriod(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        requirePeriodWriteAllowed(userId);
        payrollPeriodService.deletePeriod(userId, workspaceId, periodId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}/bonus")
    @Operation(summary = "Lock (Calculate bonuses): snapshot the period's Completed tasks, rank editors, tiered bonuses; "
            + "OPEN → LOCKED. 1603, 1197, 1199, 1357, 1348")
    public ResponseEntity<ApiResponse<PayrollPeriodLockResponse>> lockPeriod(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isPayrollBonusCalculateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(payrollBonusService.lock(userId, workspaceId, periodId)));
    }

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}/bonus")
    @Operation(summary = "Unlock (Revert bonuses): LOCKED → OPEN, snapshot/bonuses/ranks deleted; refused while a payment is "
            + "PAID or an adjustment of another period points at its items. 1603, 1355, 1197, 1357")
    public ResponseEntity<ApiResponse<PayrollPeriodResponse>> unlockPeriod(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isPayrollBonusRevertAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(payrollBonusService.unlock(userId, workspaceId, periodId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}/close")
    @Operation(summary = "Close period {reviewed: true, moveUnfinishedTo?}: LOCKED → CLOSED for good; tasks the snapshot does not "
            + "pay (not Completed, or Completed with an editor but not snapshotted) move to moveUnfinishedTo (OPEN) or 1605; "
            + "cancelled tasks leave the period; lists editors still unpaid. 1603, 1604, 1355, 1197")
    public ResponseEntity<ApiResponse<ClosePayrollPeriodResponse>> closePeriod(
            @PathVariable String workspaceId,
            @PathVariable String periodId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ClosePayrollPeriodRequest request
    ) {
        requirePeriodWriteAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(payrollPeriodService.closePeriod(userId, workspaceId, periodId, request)));
    }

    private void requirePeriodWriteAllowed(String userId) {
        if (!rateLimitService.isPayrollPeriodWriteAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }
}
