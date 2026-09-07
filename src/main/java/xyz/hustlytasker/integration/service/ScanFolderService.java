package xyz.hustlytasker.integration.service;

import xyz.hustlytasker.integration.dto.request.ScanFolderRequest;

public interface ScanFolderService {
    void scanFolder(String workspaceId, String userId, ScanFolderRequest request);
}
