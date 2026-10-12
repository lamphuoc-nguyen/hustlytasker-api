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
import xyz.hustlytasker.payroll.dto.request.UpdateBonusConfigRequest;
import xyz.hustlytasker.payroll.dto.response.BonusConfigResponse;
import xyz.hustlytasker.payroll.service.BonusConfigService;

@RestController
@RequiredArgsConstructor
@Tag(name = "Payroll Bonus Config API", description = "Payroll period round A: bonus tiers of a Profile (up to 10 ranks, each on/off with its own %)")
public class BonusConfigController {

    private final BonusConfigService bonusConfigService;
    private final RateLimitService rateLimitService;

    @GetMapping("/api/v1/profiles/{profileId}/bonus-config")
    @Operation(summary = "Bonus tiers of the profile, rank 1 first (Profile ADMIN; empty list = no bonus)")
    public ResponseEntity<ApiResponse<BonusConfigResponse>> getBonusConfig(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(bonusConfigService.getBonusConfig(userId, profileId)));
    }

    @PatchMapping("/api/v1/profiles/{profileId}/bonus-config")
    @Operation(summary = "Replace the bonus tiers: tiers[]{rank 1..10 unique, enabled, percent 0..100} (1596 otherwise)")
    public ResponseEntity<ApiResponse<BonusConfigResponse>> updateBonusConfig(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody UpdateBonusConfigRequest request
    ) {
        if (!rateLimitService.isPayrollBonusConfigUpdateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return ResponseEntity.ok(ApiResponse.success(bonusConfigService.updateBonusConfig(userId, profileId, request)));
    }
}
