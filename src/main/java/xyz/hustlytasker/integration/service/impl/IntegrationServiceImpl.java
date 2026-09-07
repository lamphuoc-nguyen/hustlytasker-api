package xyz.hustlytasker.integration.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.integration.dto.response.IntegrationResponse;
import xyz.hustlytasker.integration.entity.IntegrationToken;
import xyz.hustlytasker.integration.repository.IntegrationTokenRepository;
import xyz.hustlytasker.integration.service.IntegrationService;
import xyz.hustlytasker.integration.service.TokenEncryptionService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class IntegrationServiceImpl implements IntegrationService {

    private final IntegrationTokenRepository integrationTokenRepository;
    private final TokenEncryptionService tokenEncryptionService;
    private final WorkspaceAccessService workspaceAccessService;

    @Override
    @Transactional(readOnly = true)
    public List<IntegrationResponse> getIntegrations(String workspaceId, String userId) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        List<IntegrationToken> tokens = integrationTokenRepository.findByWorkspaceIdAndUserId(workspaceId, userId);
        return tokens.stream().map(IntegrationResponse::fromEntity).collect(Collectors.toList());
    }

    @Override
    @Transactional
    public void deleteIntegration(String workspaceId, String userId, String provider) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        
        // Revoke at provider before deleting locally
        revokeIntegrationToken(workspaceId, userId, provider);
        
        integrationTokenRepository.deleteByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, provider);
    }

    @Override
    public void revokeIntegrationToken(String workspaceId, String userId, String provider) {
        IntegrationToken token = integrationTokenRepository.findByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, provider)
            .orElse(null);
            
        if (token == null) {
            return;
        }
        
        String decryptedAccessToken = tokenEncryptionService.decryptToken(token.getAccessToken());
        String decryptedRefreshToken = tokenEncryptionService.decryptToken(token.getRefreshToken());
        
        // Here we would call the actual provider API (Google, Frame.io) to revoke the token.
        // For example: HTTP POST https://oauth2.googleapis.com/revoke?token={decryptedRefreshToken}
        log.info("Revoking token for provider {} in workspace {} by user {}", provider, workspaceId, userId);
    }
}
