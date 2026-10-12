package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** W5-C — the public unsubscribe page of a contact's client emails (preview on GET, the opt-out on POST). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientContactUnsubscribeResponse {

    /** {@code a*****a@example.com} — enough to recognise one's own address, not to harvest it. */
    private String maskedEmail;
    private boolean unsubscribed;
}
