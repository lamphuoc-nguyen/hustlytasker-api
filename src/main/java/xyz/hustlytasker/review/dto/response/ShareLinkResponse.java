package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.ShareLink;

import java.time.LocalDateTime;
import java.util.List;

/**
 * RV C5/F — link {@code /r/[slug]} trả cho nhân viên. Không bao giờ mang {@code passwordHash}: chỉ {@code hasPassword}.
 *
 * <p>{@code items} chỉ có ở đường tạo/chi tiết (F1/F3); danh sách (F2) và "Copy link khách" (C5) để null — một trang 200 link
 * không cần 200 câu tra mục.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ShareLinkResponse {

    private String id;
    private String slug;
    private String url;
    private String workspaceId;
    private String name;
    private String taskId;
    private boolean allowComments;
    private boolean allowDownload;
    private boolean downloadOnlyWhenApproved;
    private boolean showAllVersions;
    private boolean hasPassword;
    private LocalDateTime expiresAt;
    private LocalDateTime revokedAt;
    private int viewCount;
    private LocalDateTime lastViewedAt;
    private int rowVersion;
    private String createdById;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private List<Item> items;

    /** Một mục trong board của link — chỉ nhánh {@code assetId} (xem javadoc {@code ShareLinkItem}). */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Item {
        private String assetId;
        private String name;
        private int sortIndex;
    }

    /** {@code url} ghép đúng như productLink của bridge approve-send ({@code TaskSyncServiceImpl.onTaskSentToClient}). */
    public static ShareLinkResponse fromEntity(ShareLink share, String clientPortalBaseUrl) {
        return fromEntity(share, clientPortalBaseUrl, null);
    }

    public static ShareLinkResponse fromEntity(ShareLink share, String clientPortalBaseUrl, List<Item> items) {
        return ShareLinkResponse.builder()
                .id(share.getId())
                .slug(share.getSlug())
                .url(clientPortalBaseUrl + "/r/" + share.getSlug())
                .workspaceId(share.getWorkspaceId())
                .name(share.getName())
                .taskId(share.getTaskId())
                .allowComments(share.isAllowComments())
                .allowDownload(share.isAllowDownload())
                .downloadOnlyWhenApproved(share.isDownloadOnlyWhenApproved())
                .showAllVersions(share.isShowAllVersions())
                .hasPassword(share.getPasswordHash() != null)
                .expiresAt(share.getExpiresAt())
                .revokedAt(share.getRevokedAt())
                .viewCount(share.getViewCount() == null ? 0 : share.getViewCount())
                .lastViewedAt(share.getLastViewedAt())
                .rowVersion(share.getRowVersion() == null ? 0 : share.getRowVersion())
                .createdById(share.getCreatedById())
                .createdAt(share.getCreatedAt())
                .updatedAt(share.getUpdatedAt())
                .items(items)
                .build();
    }
}
