package xyz.hustlytasker.finance.controller;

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
import xyz.hustlytasker.finance.dto.request.BillingProfileRequest;
import xyz.hustlytasker.finance.dto.response.BillingProfileResponse;
import xyz.hustlytasker.finance.service.BillingProfileService;

import java.util.List;

/** F14 msg#11-13 {@code getBillingProfiles} + CRUD (D8 — không sequence coverage riêng, checklist §1 D8). */
@RestController
@RequiredArgsConstructor
@Tag(name = "Finance · Billing profile API", description = "F14: hồ sơ ngân hàng dùng để phát hành hoá đơn")
public class FinanceBillingProfileController {

    private final BillingProfileService billingProfileService;
    private final RateLimitService rateLimitService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/finance/billing-profiles")
    @Operation(summary = "msg#11-13 getBillingProfiles")
    public ResponseEntity<ApiResponse<List<BillingProfileResponse>>> getBillingProfiles(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                billingProfileService.getBillingProfiles(userId, workspaceId)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/finance/billing-profiles")
    @Operation(summary = "D8 createBillingProfile")
    public ResponseEntity<ApiResponse<BillingProfileResponse>> createBillingProfile(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody BillingProfileRequest request
    ) {
        if (!rateLimitService.isFinanceBillingProfileWriteAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                billingProfileService.createBillingProfile(userId, workspaceId, request)));
    }

    @PutMapping("/api/v1/workspaces/{workspaceId}/finance/billing-profiles/{billingProfileId}")
    @Operation(summary = "D8 updateBillingProfile")
    public ResponseEntity<ApiResponse<BillingProfileResponse>> updateBillingProfile(
            @PathVariable String workspaceId,
            @PathVariable String billingProfileId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody BillingProfileRequest request
    ) {
        if (!rateLimitService.isFinanceBillingProfileWriteAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(
                billingProfileService.updateBillingProfile(userId, workspaceId, billingProfileId, request)));
    }

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/finance/billing-profiles/{billingProfileId}")
    @Operation(summary = "D8 deleteBillingProfile")
    public ResponseEntity<ApiResponse<Void>> deleteBillingProfile(
            @PathVariable String workspaceId,
            @PathVariable String billingProfileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        if (!rateLimitService.isFinanceBillingProfileWriteAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        billingProfileService.deleteBillingProfile(userId, workspaceId, billingProfileId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
