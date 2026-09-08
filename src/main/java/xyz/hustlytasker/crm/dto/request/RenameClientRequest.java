package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Renames an existing client — {@code workspaceId}/{@code clientId} come from the path, same
 * convention as {@link MoveClientRequest}. Deliberately narrow (name only, same precedent as
 * {@link MoveClientRequest} touching only {@code parentId}) rather than reopening the general
 * {@code updateClient} that {@link xyz.hustlytasker.crm.service.ClientService} left unsigned — see
 * that interface's javadoc for why, and its "Client rename" paragraph for why this one field is an
 * exception (same reasoning {@code moveClient} used for {@code parentId}, and {@code reorderClients}
 * for {@code sortOrder}: a specific product ask, not a general-purpose PATCH).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RenameClientRequest {

    @NotBlank(message = "name không được để trống")
    private String name;
}
