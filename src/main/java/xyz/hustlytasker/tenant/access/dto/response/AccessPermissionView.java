package xyz.hustlytasker.tenant.access.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * One key's effective scope. {@code clientIds}: the expanded project ids (sub-clients included) for PROJECTS, or the bound of
 * an OWN that was clamped to projects; empty otherwise. {@code source}: ROLE_DEFAULT | OWNER | DELEGATED | MIGRATION.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AccessPermissionView {
    private String mode;
    private List<Integer> clientIds;
    private String source;
}
