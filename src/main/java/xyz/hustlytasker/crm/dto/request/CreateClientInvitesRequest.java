package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** W5-C — "Share -> Invite client": the contacts to invite to one task. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CreateClientInvitesRequest {

    @NotEmpty
    @Size(max = 20)
    private List<String> contactIds;
}
