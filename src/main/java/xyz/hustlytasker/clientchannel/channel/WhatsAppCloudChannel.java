package xyz.hustlytasker.clientchannel.channel;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import xyz.hustlytasker.auth.service.MailBrand;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.config.ClientChannelProperties;
import xyz.hustlytasker.clientchannel.content.ClientMessageTexts;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * W5-C — Meta WhatsApp Cloud API: {@code POST {base}/{api-version}/{phone-number-id}/messages} with a TEMPLATE message
 * (the only kind a business may send first): the approved template of the message kind, its language, and the ordered
 * body parameters from {@link ClientMessageTexts}.
 *
 * <p><b>Mocked until the owner provides keys</b> ({@code app.client-channels.whatsapp.mock}: true in code, pinned true
 * in the local profile, prod default true): the payload is logged as {@code [WHATSAPP MOCK]} with the phone and link
 * masked, and the delivery is recorded MOCKED. Unmocked without a phone-number id or token, a message is SKIPPED (and the
 * gap is logged at startup) — a secondary feature does not take the app down at boot.
 */
@Slf4j
@Component
public class WhatsAppCloudChannel implements ClientChannelSender {

    private final ClientChannelProperties properties;
    private final RestClient restClient;

    @Autowired
    public WhatsAppCloudChannel(ClientChannelProperties properties) {
        this(properties, defaultBuilder(properties));
    }

    /** Tests pass a builder bound to {@code MockRestServiceServer} — no network. */
    WhatsAppCloudChannel(ClientChannelProperties properties, RestClient.Builder builder) {
        this.properties = properties;
        this.restClient = builder.baseUrl(properties.getWhatsapp().getBaseUrl()).build();
        ClientChannelProperties.WhatsApp wa = properties.getWhatsapp();
        if (!wa.isMock() && (blank(wa.getPhoneNumberId()) || blank(wa.getAccessToken()))) {
            log.error("W5-C: app.client-channels.whatsapp.mock=false but WHATSAPP_PHONE_NUMBER_ID / WHATSAPP_ACCESS_TOKEN "
                    + "is empty — every WhatsApp client message will be SKIPPED until both are set");
        }
    }

    private static RestClient.Builder defaultBuilder(ClientChannelProperties properties) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(properties.getConnectTimeoutSeconds()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        factory.setReadTimeout(Duration.ofSeconds(properties.getReadTimeoutSeconds()));
        return RestClient.builder().requestFactory(factory);
    }

    @Override
    public ClientChannel channel() {
        return ClientChannel.WHATSAPP;
    }

    @Override
    public Outcome deliver(ClientMessage message, ClientRecipient recipient, ClientMessageTexts.Rendered content,
                           MailBrand brand) {
        ClientChannelProperties.WhatsApp wa = properties.getWhatsapp();
        if (blank(recipient.phoneE164())) {
            return Outcome.skipped("no phone number");
        }
        String template = wa.getTemplates().get(message.kind().configKey());
        if (blank(template)) {
            return Outcome.skipped("no WhatsApp template for " + message.kind());
        }
        if (content.whatsappParams().isEmpty()) {
            return Outcome.skipped("a template parameter is missing (no link?)");
        }
        Map<String, Object> payload = payload(recipient.phoneE164(), template, wa.getLanguage(), content.whatsappParams());
        if (wa.isMock()) {
            log.info("[WHATSAPP MOCK] {}", masked(payload, recipient));
            return Outcome.mocked();
        }
        if (blank(wa.getPhoneNumberId()) || blank(wa.getAccessToken())) {
            return Outcome.skipped("WhatsApp is not configured");
        }
        restClient.post()
                .uri("/{version}/{phoneNumberId}/messages", wa.getApiVersion(), wa.getPhoneNumberId())
                .header("Authorization", "Bearer " + wa.getAccessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toBodilessEntity();
        return Outcome.sent();
    }

    /** The Cloud API body: {@code to} is the E.164 number without '+'. */
    static Map<String, Object> payload(String phoneE164, String template, String language, List<String> params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messaging_product", "whatsapp");
        body.put("recipient_type", "individual");
        body.put("to", phoneE164.startsWith("+") ? phoneE164.substring(1) : phoneE164);
        body.put("type", "template");
        body.put("template", Map.of(
                "name", template,
                "language", Map.of("code", language),
                "components", List.of(Map.of(
                        "type", "body",
                        "parameters", params.stream().map(p -> Map.of("type", "text", "text", p)).toList()))));
        return body;
    }

    /** The mock log line: the payload as sent, except the phone (last 4) and any link (scheme + host only). */
    private static String masked(Map<String, Object> payload, ClientRecipient recipient) {
        String text = payload.toString();
        String phone = recipient.phoneE164().startsWith("+") ? recipient.phoneE164().substring(1) : recipient.phoneE164();
        text = text.replace(phone, "…" + phone.substring(Math.max(0, phone.length() - 4)));
        return text.replaceAll("(https?://[^/\\s,}\\]]+)/[^\\s,}\\]]*", "$1/…");
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
