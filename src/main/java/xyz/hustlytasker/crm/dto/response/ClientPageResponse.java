package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.crm.dto.request.ClientPageRequest;

import java.time.LocalDateTime;
import java.util.List;

/** One project page. A DOCUMENT has {@code content} and no links; a LINKS page has {@code links} and empty content. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientPageResponse {

    private String id;
    private Integer clientId;
    private String kind;
    private String section;
    private String title;
    private String content;
    private List<ClientPageRequest.Link> links;
    private String createdById;
    private String updatedById;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
