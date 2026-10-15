package xyz.hustlytasker.tenant.access.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/** {@code PUT /workspaces/{ws}/members/{userId}/managed-projects} — replaces the list; empty clears it (own tasks only). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetManagedProjectsRequest {
    private List<Integer> clientIds;
}
