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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.request.ClientContactRequest;
import xyz.hustlytasker.crm.dto.response.ClientContactResponse;
import xyz.hustlytasker.crm.service.ClientContactService;

import java.util.List;

/** W5-C — the client contact directory of a brand / project. OWNER/ADMIN only: contact details are PII. */
@RestController
@RequiredArgsConstructor
@Tag(name = "CRM · Client contacts", description = "W5-C: who at the client hears about their tasks, and on which channels")
public class ClientContactController {

    private static final String BASE = "/api/v1/workspaces/{workspaceId}/crm/clients/{clientId}/contacts";

    private final ClientContactService clientContactService;
    private final RateLimitService rateLimitService;

    @GetMapping(BASE)
    @Operation(summary = "Contacts of a brand (path = brand or one of its projects; ?projectId narrows to who hears about that project)")
    public ResponseEntity<ApiResponse<List<ClientContactResponse>>> listContacts(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @RequestParam(required = false) Integer projectId,
            @RequestParam(defaultValue = "false") boolean includeArchived,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                clientContactService.listContacts(userId, workspaceId, clientId, projectId, includeArchived)));
    }

    @PostMapping(BASE)
    @Operation(summary = "Add a contact (name; email / E.164 phone / Slack webhook; channel toggles need their address)")
    public ResponseEntity<ApiResponse<ClientContactResponse>> createContact(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ClientContactRequest request
    ) {
        requireWriteAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(
                clientContactService.createContact(userId, workspaceId, clientId, request)));
    }

    @PutMapping(BASE + "/{contactId}")
    @Operation(summary = "Replace a contact's details (slackWebhookUrl: null keeps, \"\" removes, a value replaces)")
    public ResponseEntity<ApiResponse<ClientContactResponse>> updateContact(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @PathVariable String contactId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ClientContactRequest request
    ) {
        requireWriteAllowed(userId);
        return ResponseEntity.ok(ApiResponse.success(
                clientContactService.updateContact(userId, workspaceId, clientId, contactId, request)));
    }

    @DeleteMapping(BASE + "/{contactId}")
    @Operation(summary = "Archive a contact: their personal links stop working and their open sessions end",
            description = "Also ends the password unlocks those opens were given. A client who already landed still knows "
                    + "the task's /r/ link: to cut that off too, revoke or rotate the task's client link. Narrowing a "
                    + "contact to another project (PUT) ends their sessions on the tasks they no longer fit the same way.")
    public ResponseEntity<ApiResponse<Void>> archiveContact(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @PathVariable String contactId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        requireWriteAllowed(userId);
        clientContactService.archiveContact(userId, workspaceId, clientId, contactId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    private void requireWriteAllowed(String userId) {
        if (!rateLimitService.isClientContactWriteAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }
}
