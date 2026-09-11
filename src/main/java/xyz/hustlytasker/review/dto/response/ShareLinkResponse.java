package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.ShareLink;

import java.time.LocalDateTime;

/** RV C5 — link {@code /r/[slug]} trả cho nhân viên. Không bao giờ mang {@code passwordHash}. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ShareLinkResponse {

    private String id;
    private String slug;
    private String url;
    private String name;
    private String taskId;
    private boolean allowComments;
    private boolean allowDownload;
    private LocalDateTime expiresAt;
    private LocalDateTime revokedAt;
    private String createdById;
    private LocalDateTime createdAt;

    /** {@code url} ghép đúng như productLink của bridge approve-send ({@code TaskSyncServiceImpl.onTaskSentToClient}). */
    public static ShareLinkResponse fromEntity(ShareLink share, String clientPortalBaseUrl) {
        return ShareLinkResponse.builder()
                .id(share.getId())
                .slug(share.getSlug())
                .url(clientPortalBaseUrl + "/r/" + share.getSlug())
                .name(share.getName())
                .taskId(share.getTaskId())
                .allowComments(share.isAllowComments())
                .allowDownload(share.isAllowDownload())
                .expiresAt(share.getExpiresAt())
                .revokedAt(share.getRevokedAt())
                .createdById(share.getCreatedById())
                .createdAt(share.getCreatedAt())
                .build();
    }
}
