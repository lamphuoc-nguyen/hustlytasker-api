package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.crm.entity.ClientLink;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientLinkResponse {

    private String id;
    private Integer clientId;
    private String url;
    private String label;
    private String access;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** Video review R3 (Q1 = C) — a workspace's own link; same shape as before, so the card needs no change. */
    public static ClientLinkResponse fromEntity(xyz.hustlytasker.crm.entity.ProjectWorkspaceLink link) {
        return ClientLinkResponse.builder()
                .id(link.getId())
                .clientId(link.getClientId())
                .url(link.getUrl())
                .label(link.getLabel())
                .access(link.getAccess().name())
                .createdAt(link.getCreatedAt())
                .updatedAt(link.getUpdatedAt())
                .build();
    }

    public static ClientLinkResponse fromEntity(ClientLink link) {
        return ClientLinkResponse.builder()
                .id(link.getId())
                .clientId(link.getClientId())
                .url(link.getUrl())
                .label(link.getLabel())
                .access(link.getAccess().name())
                .createdAt(link.getCreatedAt())
                .updatedAt(link.getUpdatedAt())
                .build();
    }
}
