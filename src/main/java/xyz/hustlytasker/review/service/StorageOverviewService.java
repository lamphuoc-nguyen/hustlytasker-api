package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.response.StorageBreakdownResponse;
import xyz.hustlytasker.review.dto.response.StorageFileSearchResponse;

import java.time.LocalDateTime;

/**
 * Velox Storage page (VX-D24). Workspace managers (ADMIN+) of the workspace in the URL; readable while the plan is
 * locked, since a full plan is exactly when someone needs to find what to clean.
 */
public interface StorageOverviewService {

    /** Bytes by category for the agency that owns {@code workspaceId}, across all of its workspaces. */
    StorageBreakdownResponse breakdown(String callerUserId, String workspaceId);

    /**
     * Live files of {@code workspaceId} matching every given filter (null = any): name contains {@code query};
     * {@code category} DELIVERABLE/RAW_SOURCE; {@code clientId}; {@code mediaKind}; current version at least
     * {@code minBytes}; uploaded since {@code since}. {@code sort}: size (default) | updated | name.
     */
    StorageFileSearchResponse search(String callerUserId, String workspaceId, String query, String category,
                                     String clientId, String mediaKind, Long minBytes, LocalDateTime since,
                                     String sort, int limit);
}
