package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Turns a client's portal task requests on or off — {@code workspaceId}/{@code clientId} come from the
 * path, same convention as {@link RenameClientRequest}. One field, same narrow-PATCH precedent as
 * {@link RenameClientRequest}/{@link MoveClientRequest}: a specific product ask (the "Receive requests"
 * switch in the share-link dialog), not a general-purpose update.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetClientAcceptsRequestsRequest {

    @NotNull(message = "acceptsRequests không được để trống")
    private Boolean acceptsRequests;
}
