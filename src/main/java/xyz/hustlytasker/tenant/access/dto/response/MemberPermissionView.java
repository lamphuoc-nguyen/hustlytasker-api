package xyz.hustlytasker.tenant.access.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** One key of one person in the Access panel: the effective result plus the two stored slots behind it. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MemberPermissionView {
    private String mode;
    private List<Integer> clientIds;
    private String source;
    /** The Owner slot (OWNER_DIRECT or MIGRATION); null = "use role default". */
    private AccessGrantRowView ownerRow;
    /** The delegated slot; null when no Supervisor set one. */
    private AccessGrantRowView delegatedRow;
}
