package xyz.hustlytasker.clientchannel.channel;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import xyz.hustlytasker.auth.service.MailBrand;
import xyz.hustlytasker.clientchannel.api.ClientAddresses;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.config.ClientChannelProperties;
import xyz.hustlytasker.clientchannel.content.ClientMessageTexts;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

/**
 * W5-C — the client's own Slack incoming webhook: {@code POST {"text": …}} (short, with the link).
 *
 * <p><b>SSRF</b>: the URL is agency-typed, so it is checked again here with {@link ClientAddresses#isSlackWebhook} (the
 * contact service already refused anything else) — https, host exactly {@code hooks.slack.com}, path
 * {@code /services/…}. Redirects are never followed. The URL is a secret: never logged, never stored in the delivery log
 * (a Slack delivery is keyed by the contact id).
 *
 * <p>Mocked in local and test ({@code app.client-channels.slack.mock}, pinned true in the local profile): logged as
 * {@code [SLACK MOCK]} with the link masked, recorded MOCKED.
 */
@Slf4j
@Component
public class SlackClientChannel implements ClientChannelSender {

    private final ClientChannelProperties properties;
    private final RestClient restClient;

    @Autowired
    public SlackClientChannel(ClientChannelProperties properties) {
        this(properties, defaultBuilder(properties));
    }

    /** Tests pass a builder bound to {@code MockRestServiceServer} — no network. */
    SlackClientChannel(ClientChannelProperties properties, RestClient.Builder builder) {
        this.properties = properties;
        this.restClient = builder.build();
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
        return ClientChannel.SLACK;
    }

    @Override
    public Outcome deliver(ClientMessage message, ClientRecipient recipient, ClientMessageTexts.Rendered content,
                           MailBrand brand) {
        if (!ClientAddresses.isSlackWebhook(recipient.slackWebhookUrl())) {
            return Outcome.skipped("no valid Slack webhook");
        }
        if (properties.getSlack().isMock()) {
            log.info("[SLACK MOCK] contactId={} text={}", recipient.contactId(),
                    content.slackText().replaceAll("<(https?://[^/|>]+)/[^|>]*\\|", "<$1/…|"));
            return Outcome.mocked();
        }
        restClient.post()
                .uri(URI.create(recipient.slackWebhookUrl().trim()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("text", content.slackText()))
                .retrieve()
                .toBodilessEntity();
        return Outcome.sent();
    }
}
