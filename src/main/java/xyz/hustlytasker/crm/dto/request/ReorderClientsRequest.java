package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * Drag-and-drop reorder of the caller's root clients on the CRM list. {@code orderedIds} must contain
 * exactly the same set of ids as the caller's current ACTIVE root clients — see
 * {@code ClientService#reorderClients} for the mismatch guard ({@code CRM_CLIENT_REORDER_MISMATCH}).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReorderClientsRequest {

    @NotEmpty(message = "orderedIds không được để trống")
    private List<Integer> orderedIds;
}
