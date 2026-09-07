package xyz.hustlytasker.integration.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.integration.dto.request.ScanFolderRequest;
import xyz.hustlytasker.integration.entity.IntegrationToken;
import xyz.hustlytasker.integration.repository.IntegrationTokenRepository;
import xyz.hustlytasker.integration.service.ScanFolderService;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.task.dto.request.CreateTaskBatchRequest;
import xyz.hustlytasker.task.service.TaskService;

import java.util.ArrayList;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class ScanFolderServiceImpl implements ScanFolderService {

    private final WorkspaceAccessService workspaceAccessService;
    private final IntegrationTokenRepository tokenRepository;
    private final TaskService taskService;
    
    // In a real scenario, this would be injected via a rate limit service or Redis cache.
    // We mock the limit check here based on diagram "limitDb 10 per 60s".
    
    @Override
    public void scanFolder(String workspaceId, String userId, ScanFolderRequest request) {
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        
        checkRateLimit(userId);
        
        String provider = parseCloudLink(request.getCloudLink());
        
        // 1. Fetch token if provider is supported
        Optional<IntegrationToken> tokenOpt = tokenRepository.findByWorkspaceIdAndUserIdAndProvider(workspaceId, userId, provider);
        if (tokenOpt.isPresent()) {
            // refresh token if needed (via IntegrationTokensLib)
            log.info("Using integration token for provider: {}", provider);
        } else {
            log.warn("No integration token found for provider {}, scanning public link", provider);
        }
        
        // 2. recursiveScanFolder via cloud API
        log.info("Scanning folder: {}", request.getCloudLink());
        // (Mock scanning process)
        
        // 3. rawTreeToScanInput (VeloxV4Adapter equivalent)
        // 4. runEngineV4
        CreateTaskBatchRequest batchRequest = new CreateTaskBatchRequest();
        batchRequest.setSkipInvalid(true);
        batchRequest.setRows(new ArrayList<>());
        
        // This simulates VeloxV4Engine.runEngineV4 which delegates to TaskService batch creation
        taskService.createTaskBatch(userId, workspaceId, batchRequest);
        
        log.info("Successfully scanned and dispatched to engine");
    }
    
    private void checkRateLimit(String userId) {
        // Implement limit logic (10 requests per 60 seconds)
        // E.g., via Bucket4j or Spring Data Redis
    }
    
    private String parseCloudLink(String url) {
        if (url == null) return "unknown";
        if (url.contains("drive.google.com")) return "google";
        if (url.contains("dropbox.com")) return "dropbox";
        if (url.contains("frame.io")) return "frameio";
        return "unknown";
    }
}
