package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.response.NotificationLogResponse;
import xyz.hustlytasker.task.service.NotificationLogService;

import java.time.LocalDateTime;

@RestController
@RequiredArgsConstructor
@Tag(name = "Notification log API", description = "What went out to the team about this workspace's tasks, and invitations")
public class NotificationLogController {

    private final NotificationLogService notificationLogService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/notification-log")
    @Operation(summary = "Notification log, newest first (workspace ADMIN+). Page back with ?before=<nextBefore>.")
    public ResponseEntity<ApiResponse<NotificationLogResponse>> log(
            @PathVariable String workspaceId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime before,
            @RequestParam(defaultValue = "100") int limit,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(notificationLogService.log(userId, workspaceId, before, limit)));
    }
}
