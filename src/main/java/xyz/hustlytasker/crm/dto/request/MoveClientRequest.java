package xyz.hustlytasker.crm.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Reparents an existing client (root or sub-client) under a different root client — drag-and-drop
 * "move to a new client" on the CRM list. {@code workspaceId}/{@code clientId} come from the path,
 * only the destination is in the body (same convention as {@link CreateClientRequest}).
 *
 * <p>{@code parentId} is nullable: a non-null value reparents under that ACTIVE root client, and
 * {@code null} promotes the client to a root client itself (removes any current parent) — the CRM
 * list's "make this the client" action for a sub-client, and a no-op for a client already at root.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MoveClientRequest {

    /** Null promotes the client to a root client (no parent). */
    private Integer parentId;
}
