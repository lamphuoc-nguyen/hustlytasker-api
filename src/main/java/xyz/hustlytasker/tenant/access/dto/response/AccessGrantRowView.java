package xyz.hustlytasker.tenant.access.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * A stored grant row as written (not clamped): the Owner slot or the delegated slot. {@code clientIds} is the stored list.
 * {@code active}: for a delegated row, whether it currently applies (its delegation active, the person in its population).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AccessGrantRowView {
    private String mode;
    private List<Integer> clientIds;
    private String source;
    private String grantedById;
    private String delegationId;
    private Boolean active;
    private LocalDateTime updatedAt;
}
