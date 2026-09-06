package xyz.hustlytasker.availability.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.availability.dto.response.AvailabilityWeekResponse;
import xyz.hustlytasker.availability.service.AvailabilityService;

import java.time.LocalDateTime;

@RestController
@RequestMapping("/api/v1/workspaces/{workspaceId}/availability")
@RequiredArgsConstructor
public class AvailabilityController {

    private final AvailabilityService availabilityService;

    @GetMapping("/me")
    public ResponseEntity<AvailabilityWeekResponse> getMyAvailabilityWeek(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime start,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime end
    ) {
        return ResponseEntity.ok(availabilityService.getMyAvailabilityWeek(workspaceId, userDetails.getId(), start, end));
    }

    @GetMapping("/admin")
    public ResponseEntity<AvailabilityWeekResponse> getAdminAvailabilityWeek(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime start,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime end
    ) {
        return ResponseEntity.ok(availabilityService.getAdminAvailabilityWeek(workspaceId, userDetails.getId(), start, end));
    }

    @PutMapping("/me/daily")
    public ResponseEntity<Void> saveMyDailyAvailability(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @jakarta.validation.Valid @RequestBody xyz.hustlytasker.availability.dto.request.SaveDailyAvailabilityRequest request
    ) {
        availabilityService.saveMyDailyAvailability(workspaceId, userDetails.getId(), request);
        return ResponseEntity.ok().build();
    }

    @PutMapping("/rules")
    public ResponseEntity<Void> upsertScheduleRule(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @jakarta.validation.Valid @RequestBody xyz.hustlytasker.availability.dto.request.UpsertScheduleRuleRequest request
    ) {
        availabilityService.upsertScheduleRule(workspaceId, userDetails.getId(), request);
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/rules/{ruleId}")
    public ResponseEntity<Void> deleteScheduleRule(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @PathVariable String ruleId
    ) {
        availabilityService.deleteScheduleRule(workspaceId, userDetails.getId(), ruleId);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/exceptions/batch")
    public ResponseEntity<Void> createBatchScheduleExceptions(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @jakarta.validation.Valid @RequestBody java.util.List<xyz.hustlytasker.availability.dto.request.BatchScheduleExceptionRequest> requests
    ) {
        availabilityService.createBatchScheduleExceptions(workspaceId, userDetails.getId(), requests);
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/exceptions/{exceptionId}")
    public ResponseEntity<Void> deleteScheduleException(
        @PathVariable String workspaceId,
        @AuthenticationPrincipal CustomUserDetails userDetails,
        @PathVariable String exceptionId
    ) {
        availabilityService.deleteScheduleException(workspaceId, userDetails.getId(), exceptionId);
        return ResponseEntity.ok().build();
    }
}
