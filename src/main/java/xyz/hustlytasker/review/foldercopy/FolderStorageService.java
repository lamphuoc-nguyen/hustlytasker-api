package xyz.hustlytasker.review.foldercopy;

import java.util.List;

/** R4 storage boundary. Copies only independent asset/version identities; never task bindings or client access. */
public interface FolderStorageService {
    record Asset(String id, String name, String mediaKind, int versions, long sizeBytes, String hash, boolean ready, boolean allVersionsReady) {}
    record Copied(String sourceId, String targetId, String outcome, String hash) {}
    String ensureRoot(String caller, String workspaceId, String folderId, boolean preparingCopy);
    String existingRoot(String workspaceId, String folderId);
    List<Asset> parentAssets(String caller, String workspaceId, Integer clientId);
    List<Copied> copyAssets(String caller, String workspaceId, String folderId, List<String> assetIds,
                           boolean allVersions, java.util.Map<String, String> expectedHashes);
    boolean revertAsset(String caller, String workspaceId, String folderId, String assetId, String copiedHash);
}
