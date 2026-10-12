package xyz.hustlytasker.clientchannel.channel;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * W5-C — the Meta WhatsApp Cloud API request, asserted against a MOCKED HTTP client (MockRestServiceServer: nothing
 * leaves the JVM — no test may call graph.facebook.com).
 */
class WhatsAppCloudChannelTest {

    private static final String LINK = "https://hustlytasker.xyz/r/i/tok123";
    private static final ClientRecipient ANNA = ClientRecipient.builder().contactId("c1").name("Anna")
            .phoneE164("+84901234567").channels(Set.of(ClientChannel.WHATSAPP)).personalLink(LINK).build();
    private static final ClientMessage INVITE = ClientMessage.builder().kind(ClientMessageKind.INVITE).workspaceId("ws")
            .taskId("t1").taskTitle("Spring teaser").eventKey("client-invite:i1").build();

    private static ClientChannelProperties live() {
        ClientChannelProperties props = new ClientChannelProperties();
        props.getWhatsapp().setMock(false);
        props.getWhatsapp().setPhoneNumberId("1098765432");
        props.getWhatsapp().setAccessToken("EAAG-test-token");
        props.getWhatsapp().setApiVersion("v23.0");
        props.getWhatsapp().setLanguage("en");
        return props;
    }

    private static ClientMessageTexts.Rendered render(ClientMessage message) {
        return ClientMessageTexts.render(message, ANNA, "Northstar Studio");
    }

    @Test
    void sendsAnApprovedTemplate_withOrderedBodyParameters() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudChannel channel = new WhatsAppCloudChannel(live(), builder);

        server.expect(requestTo("https://graph.facebook.com/v23.0/1098765432/messages"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer EAAG-test-token"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {
                          "messaging_product": "whatsapp",
                          "recipient_type": "individual",
                          "to": "84901234567",
                          "type": "template",
                          "template": {
                            "name": "velox_client_invite",
                            "language": {"code": "en"},
                            "components": [{
                              "type": "body",
                              "parameters": [
                                {"type": "text", "text": "Anna"},
                                {"type": "text", "text": "Northstar Studio"},
                                {"type": "text", "text": "Spring teaser"},
                                {"type": "text", "text": "https://hustlytasker.xyz/r/i/tok123"}
                              ]
                            }]
                          }
                        }
                        """))
                .andRespond(withSuccess("{\"messages\":[{\"id\":\"wamid.TEST\"}]}", MediaType.APPLICATION_JSON));

        ClientChannelSender.Outcome outcome = channel.deliver(INVITE, ANNA, render(INVITE), MailBrand.product());

        assertEquals(ClientDeliveryStatus.SENT, outcome.status());
        server.verify();
    }

    @Test
    void mock_logsAndRecordsMocked_withoutAnyHttpCall() {
        ClientChannelProperties props = live();
        props.getWhatsapp().setMock(true);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build(); // no expectation: any call fails
        WhatsAppCloudChannel channel = new WhatsAppCloudChannel(props, builder);

        assertEquals(ClientDeliveryStatus.MOCKED, channel.deliver(INVITE, ANNA, render(INVITE), MailBrand.product()).status());
        server.verify();
    }

    @Test
    void metaRefusal_throws_andIsRecordedWithStatusAndBody_only() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        WhatsAppCloudChannel channel = new WhatsAppCloudChannel(live(), builder);
        server.expect(requestTo("https://graph.facebook.com/v23.0/1098765432/messages"))
                .andRespond(withBadRequest().body("{\"error\":{\"message\":\"Template name does not exist\"}}")
                        .contentType(MediaType.APPLICATION_JSON));

        RestClientResponseException e = assertThrows(RestClientResponseException.class,
                () -> channel.deliver(INVITE, ANNA, render(INVITE), MailBrand.product()));
        String recorded = ClientChannelSender.Outcome.safeError(e);
        assertTrue(recorded.startsWith("HTTP 400: "), recorded);
        assertTrue(recorded.contains("Template name does not exist"), recorded);
        assertTrue(!recorded.contains("EAAG-test-token"), recorded);
    }

    @Test
    void noTemplate_unconfigured_orNoPhone_isSkipped() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        ClientChannelProperties noTemplate = live();
        noTemplate.getWhatsapp().getTemplates().remove("invite");
        assertEquals(ClientDeliveryStatus.SKIPPED, new WhatsAppCloudChannel(noTemplate, builder)
                .deliver(INVITE, ANNA, render(INVITE), MailBrand.product()).status());

        ClientChannelProperties noKeys = live();
        noKeys.getWhatsapp().setAccessToken("");
        assertEquals(ClientDeliveryStatus.SKIPPED, new WhatsAppCloudChannel(noKeys, RestClient.builder())
                .deliver(INVITE, ANNA, render(INVITE), MailBrand.product()).status());

        ClientRecipient noPhone = ANNA.toBuilder().phoneE164(null).build();
        assertEquals(ClientDeliveryStatus.SKIPPED, new WhatsAppCloudChannel(live(), RestClient.builder())
                .deliver(INVITE, noPhone, render(INVITE), MailBrand.product()).status());
        server.verify();
    }
}
