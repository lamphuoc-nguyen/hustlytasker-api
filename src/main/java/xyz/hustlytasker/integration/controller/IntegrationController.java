package xyz.hustlytasker.integration.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.integration.dto.response.IntegrationResponse;
import xyz.hustlytasker.integration.service.IntegrationService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/workspaces/{workspaceId}/integrations")
@RequiredArgsConstructor
public class IntegrationController {

    private final IntegrationService integrationService;

    @GetMapping
    public ResponseEntity<List<IntegrationResponse>> getIntegrations(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        return ResponseEntity.ok(integrationService.getIntegrations(workspaceId, userDetails.getId()));
    }

    @DeleteMapping("/{provider}")
    public ResponseEntity<Void> deleteIntegration(
            @PathVariable String workspaceId,
            @PathVariable String provider,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        integrationService.deleteIntegration(workspaceId, userDetails.getId(), provider);
        return ResponseEntity.noContent().build();
    }
}
