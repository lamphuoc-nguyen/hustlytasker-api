package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * A project's brief in ONE workspace — {@code brief} is {@code null} (and the stamps too) until someone writes one there.
 * Also the {@code data} of a 1616 BRIEF_REVISION_CONFLICT: the newer brief the stale save ran into.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientBriefResponse {

    private Integer clientId;
    /** Video review R3 (Q1 = C): the workspace this brief belongs to. */
    private String workspaceId;
    private String brief;
    /** Video review R3 (V01): the compare-and-set revision; 0 = no brief yet in this workspace. Send it back as baseRevision. */
    private long revision;
    private LocalDateTime updatedAt;
    private String updatedById;
}
