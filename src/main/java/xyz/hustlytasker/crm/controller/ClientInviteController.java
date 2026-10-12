package xyz.hustlytasker.crm.controller;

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
import xyz.hustlytasker.crm.dto.request.CreateClientInvitesRequest;
import xyz.hustlytasker.crm.dto.response.ClientInviteResponse;
import xyz.hustlytasker.crm.service.ClientInviteService;

import java.util.List;

/** W5-C — "Share -> Invite client" on a task: personal links for chosen contacts of the task's brand. OWNER/ADMIN only. */
@RestController
@RequiredArgsConstructor
@Tag(name = "CRM · Client invites", description = "W5-C: personal review links for a task's client contacts")
public class ClientInviteController {

    private static final String BASE = "/api/v1/tasks/{taskId}/client-invites";

    private final ClientInviteService clientInviteService;
    private final RateLimitService rateLimitService;

    @PostMapping(BASE)
    @Operation(summary = "Invite contacts (a live invite is reused); the INVITE message goes to their channels after commit")
    public ResponseEntity<ApiResponse<List<ClientInviteResponse>>> invite(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateClientInvitesRequest request
    ) {
        requireWriteAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(clientInviteService.invite(userId, taskId, request.getContactIds())));
    }

    @GetMapping(BASE)
    @Operation(summary = "The task's invites: contact, channels, status (no token, no link)")
    public ResponseEntity<ApiResponse<List<ClientInviteResponse>>> listInvites(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(clientInviteService.listInvites(userId, taskId)));
    }

    @DeleteMapping(BASE + "/{inviteId}")
    @Operation(summary = "Revoke an invite: the personal link stops working and the sessions it opened end",
            description = "Also ends the password unlocks those opens were given. A client who already landed still knows "
                    + "the task's /r/ link: to cut that off too, revoke or rotate the task's client link.")
    public ResponseEntity<ApiResponse<Void>> revoke(
            @PathVariable String taskId,
            @PathVariable String inviteId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        requireWriteAllowed(userId);
        clientInviteService.revoke(userId, taskId, inviteId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    private void requireWriteAllowed(String userId) {
        if (!rateLimitService.isClientInviteWriteAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }
}
