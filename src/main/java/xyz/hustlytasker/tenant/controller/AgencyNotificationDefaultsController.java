package xyz.hustlytasker.tenant.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.service.AgencyNotificationChannel;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * VX-E18 — an agency's notification defaults (the event × channel matrix). Lives in {@code tenant} rather than
 * {@code notification} because the access check is the agency's ({@code tenant} already depends on {@code notification};
 * the reverse would close a cycle). Read: any member of the agency's team; change: agency ADMIN+.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Agency notification defaults", description = "VX-E18 — which work events notify by which channel, agency-wide")
public class AgencyNotificationDefaultsController {

    private final ProfileAccessService profileAccessService;
    private final AgencyNotificationDefaults defaults;

    @GetMapping("/api/v1/profiles/{profileId}/notification-defaults")
    @Operation(summary = "The matrix: every event × channel, whether a send exists for it, and whether it's on")
    public ResponseEntity<ApiResponse<List<AgencyNotificationDefaults.Cell>>> get(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.USER);
        return ResponseEntity.ok(ApiResponse.success(defaults.matrix(profileId)));
    }

    /**
     * Body: {@code {"TASK_ASSIGNED": {"EMAIL": false}}}. A cell with no send behind it, or on a locked (always-on) row,
     * can't be switched — 400.
     */
    @PutMapping("/api/v1/profiles/{profileId}/notification-defaults")
    @Operation(summary = "Switch cells on/off (agency ADMIN+; cells without a send, and locked rows, are refused)")
    public ResponseEntity<ApiResponse<List<AgencyNotificationDefaults.Cell>>> put(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody Map<String, Map<String, Boolean>> body) {
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.ADMIN);
        Map<AgencyNotificationEvent, Map<AgencyNotificationChannel, Boolean>> changes = new EnumMap<>(AgencyNotificationEvent.class);
        try {
            body.forEach((eventName, byChannel) -> {
                AgencyNotificationEvent event = AgencyNotificationEvent.valueOf(eventName);
                Map<AgencyNotificationChannel, Boolean> cells = new EnumMap<>(AgencyNotificationChannel.class);
                byChannel.forEach((channelName, enabled) -> {
                    AgencyNotificationChannel channel = AgencyNotificationChannel.valueOf(channelName);
                    // W5-A: a locked row (V7 revoke, E1/E1b, overdue, reminders) always sends — not switchable either.
                    if (!event.switchable(channel) || enabled == null) {
                        throw new IllegalArgumentException("no switchable send for " + event + " on " + channel);
                    }
                    cells.put(channel, enabled);
                });
                changes.put(event, cells);
            });
        } catch (IllegalArgumentException e) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        return ResponseEntity.ok(ApiResponse.success(defaults.save(profileId, userId, changes)));
    }
}
