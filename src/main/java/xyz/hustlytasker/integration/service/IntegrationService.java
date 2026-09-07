package xyz.hustlytasker.integration.service;

import xyz.hustlytasker.integration.dto.response.IntegrationResponse;
import java.util.List;

public interface IntegrationService {
    List<IntegrationResponse> getIntegrations(String workspaceId, String userId);
    void deleteIntegration(String workspaceId, String userId, String provider);
    void revokeIntegrationToken(String workspaceId, String userId, String provider);
}
