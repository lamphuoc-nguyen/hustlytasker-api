package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * W5-C — the token of a public link (personal invite, or a contact's email unsubscribe), in the BODY: kept out of the
 * proxy's access log and the Referer header, same choice as the guest unsubscribe (F08 D3).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ClientInviteTokenRequest {

    @NotBlank
    @Size(max = 200)
    private String token;
}
