package xyz.hustlytasker.clientchannel.channel;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import xyz.hustlytasker.auth.service.MailBrand;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.config.ClientChannelProperties;
import xyz.hustlytasker.clientchannel.content.ClientMessageTexts;
import xyz.hustlytasker.clientchannel.entity.ClientDeliveryStatus;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** W5-C — the client's Slack incoming webhook, against a mocked HTTP client (no test may call hooks.slack.com). */
class SlackClientChannelTest {

    private static final String WEBHOOK = "https://hooks.slack.com/services/T000/B000/SecretXyz9";
    private static final ClientRecipient ANNA = ClientRecipient.builder().contactId("c1").name("Anna")
            .slackWebhookUrl(WEBHOOK).channels(Set.of(ClientChannel.SLACK))
            .personalLink("https://hustlytasker.xyz/r/i/tok123").build();
    private static final ClientMessage READY = ClientMessage.builder().kind(ClientMessageKind.READY_FOR_REVIEW)
            .workspaceId("ws").taskId("t1").taskTitle("Spring teaser").eventKey("ready:t1:1").build();

    private static ClientChannelProperties props(boolean mock) {
        ClientChannelProperties props = new ClientChannelProperties();
        props.getSlack().setMock(mock);
        return props;
    }

    private static ClientMessageTexts.Rendered render() {
        return ClientMessageTexts.render(READY, ANNA, "Northstar Studio");
    }

    @Test
    void postsShortTextWithTheLink_toTheContactsWebhook() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(WEBHOOK))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"text\":\"\\\"Spring teaser\\\" is ready for your review. "
                        + "<https://hustlytasker.xyz/r/i/tok123|Review now>\"}"))
                .andRespond(withSuccess("ok", null));

        assertEquals(ClientDeliveryStatus.SENT,
                new SlackClientChannel(props(false), builder).deliver(READY, ANNA, render(), MailBrand.product()).status());
        server.verify();
    }

    @Test
    void mock_recordsMocked_withoutCallingTheWebhook() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        assertEquals(ClientDeliveryStatus.MOCKED,
                new SlackClientChannel(props(true), builder).deliver(READY, ANNA, render(), MailBrand.product()).status());
        server.verify();
    }

    @Test
    void aUrlThatIsNotASlackWebhook_isNeverCalled() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ClientRecipient tampered = ANNA.toBuilder().slackWebhookUrl("https://169.254.169.254/latest/meta-data").build();
        assertEquals(ClientDeliveryStatus.SKIPPED, new SlackClientChannel(props(false), builder)
                .deliver(READY, tampered, ClientMessageTexts.render(READY, tampered, "N"), MailBrand.product()).status());
        server.verify();
    }
}
