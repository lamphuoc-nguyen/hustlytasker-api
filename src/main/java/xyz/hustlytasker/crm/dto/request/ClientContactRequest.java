package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * W5-C — create (POST) or replace (PUT) a client contact. Every field is written as sent, except
 * {@link #slackWebhookUrl}: responses never return the webhook, so on PUT {@code null} keeps the stored one, {@code ""}
 * removes it and a value replaces it.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ClientContactRequest {

    @NotBlank
    @Size(max = 120)
    private String name;

    /** Optional. Lower-cased on save. */
    @Size(max = 254)
    private String email;

    /** Optional. E.164 after removing spaces, dots, dashes and brackets: "+84 90 123 4567" is fine. */
    @Size(max = 32)
    private String phone;

    /** https://hooks.slack.com/services/... only. On PUT: null = keep, "" = remove. */
    @Size(max = 300)
    private String slackWebhookUrl;

    /** A project (sub-client) of the brand; null = the whole brand. */
    private Integer projectId;

    /*
     * Channel toggles: Boolean, not boolean — a missing (or null) key means OFF. With Jackson 3 a primitive here fails
     * the whole body (FAIL_ON_NULL_FOR_PRIMITIVES, the all-args constructor is the creator), so "{name, email}" was a 400.
     */
    private Boolean emailEnabled;

    private Boolean whatsappEnabled;

    private Boolean slackEnabled;

    @Size(max = 1000)
    private String note;
}
