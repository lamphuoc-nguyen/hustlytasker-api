package xyz.hustlytasker.availability.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.availability.dto.request.BatchScheduleExceptionsRequest;
import xyz.hustlytasker.availability.dto.request.SaveDailyAvailabilityRequest;
import xyz.hustlytasker.availability.dto.request.UpsertScheduleRuleRequest;
import xyz.hustlytasker.availability.dto.response.AvailabilityWeekResponse;
import xyz.hustlytasker.availability.service.AvailabilityService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.time.LocalDateTime;

@RestController
@RequestMapping("/api/v1/workspaces/{workspaceId}/availability")
@RequiredArgsConstructor
public class AvailabilityController {

    private final AvailabilityService availabilityService;
    private final RateLimitService rateLimitService;

    @GetMapping("/me")
    public ResponseEntity<ApiResponse<AvailabilityWeekResponse>> getMyAvailabilityWeek(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime start,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime end
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                availabilityService.getMyAvailabilityWeek(workspaceId, userDetails.getId(), start, end)));
    }

    @GetMapping("/admin")
    public ResponseEntity<ApiResponse<AvailabilityWeekResponse>> getAdminAvailabilityWeek(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime start,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime end
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                availabilityService.getAdminAvailabilityWeek(workspaceId, userDetails.getId(), start, end)));
    }

    @PutMapping("/me/daily")
    public ResponseEntity<ApiResponse<Void>> saveMyDailyAvailability(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @Valid @RequestBody SaveDailyAvailabilityRequest request
    ) {
        if (!rateLimitService.isAvailabilityWriteAllowed(userDetails.getId())) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        availabilityService.saveMyDailyAvailability(workspaceId, userDetails.getId(), request);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PutMapping("/rules")
    public ResponseEntity<ApiResponse<Void>> upsertScheduleRule(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @Valid @RequestBody UpsertScheduleRuleRequest request
    ) {
        if (!rateLimitService.isAvailabilityWriteAllowed(userDetails.getId())) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        availabilityService.upsertScheduleRule(workspaceId, userDetails.getId(), request);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @DeleteMapping("/rules/{ruleId}")
    public ResponseEntity<ApiResponse<Void>> deleteScheduleRule(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @PathVariable String ruleId
    ) {
        if (!rateLimitService.isAvailabilityWriteAllowed(userDetails.getId())) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        availabilityService.deleteScheduleRule(workspaceId, userDetails.getId(), ruleId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/exceptions/batch")
    public ResponseEntity<ApiResponse<Void>> createBatchScheduleExceptions(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @Valid @RequestBody BatchScheduleExceptionsRequest request
    ) {
        if (!rateLimitService.isAvailabilityWriteAllowed(userDetails.getId())) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        availabilityService.createBatchScheduleExceptions(workspaceId, userDetails.getId(), request.exceptions());
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @DeleteMapping("/exceptions/{exceptionId}")
    public ResponseEntity<ApiResponse<Void>> deleteScheduleException(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @PathVariable String exceptionId
    ) {
        if (!rateLimitService.isAvailabilityWriteAllowed(userDetails.getId())) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        availabilityService.deleteScheduleException(workspaceId, userDetails.getId(), exceptionId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
