package xyz.hustlytasker.clientchannel.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import xyz.hustlytasker.billing.service.AgencyBrand;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.channel.ClientChannelSender;
import xyz.hustlytasker.clientchannel.content.ClientMessageTexts;
import xyz.hustlytasker.clientchannel.repository.ClientMessageDeliveryRepository;

import java.time.Clock;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** W5-C — the messenger's rules without a database: dedupe, claim-before-send, failures recorded, never thrown. */
class ClientMessengerImplTest {

    private ClientMessageDeliveryRepository repository;
    private ClientChannelSender email;
    private ClientChannelSender slack;
    private ClientMessengerImpl messenger;

    private static final ClientMessage READY = ClientMessage.builder().kind(ClientMessageKind.READY_FOR_REVIEW)
            .workspaceId("ws").taskId("t1").taskTitle("Spring teaser").eventKey("ready:t1:1").build();

    @BeforeEach
    void setUp() {
        repository = mock(ClientMessageDeliveryRepository.class);
        email = mock(ClientChannelSender.class);
        slack = mock(ClientChannelSender.class);
        when(email.channel()).thenReturn(ClientChannel.EMAIL);
        when(slack.channel()).thenReturn(ClientChannel.SLACK);
        AgencyBrandService brands = mock(AgencyBrandService.class);
        when(brands.forWorkspace("ws")).thenReturn(new AgencyBrand("Northstar Studio", null, null, true, false));
        messenger = new ClientMessengerImpl(List.of(email, slack), repository, brands,
                mock(PlatformTransactionManager.class), Clock.systemUTC());
        when(repository.claim(anyString(), anyString(), any(), any(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(1);
        when(email.deliver(any(), any(), any(), any())).thenReturn(ClientChannelSender.Outcome.mocked());
        when(slack.deliver(any(), any(), any(), any())).thenReturn(ClientChannelSender.Outcome.mocked());
    }

    private static ClientRecipient emailRecipient(String contactId, String address) {
        return ClientRecipient.builder().contactId(contactId).name("Anna").email(address)
                .channels(Set.of(ClientChannel.EMAIL)).unsubscribeUrl("u").build();
    }

    @Test
    void samePersonTwiceInOneCall_getsOneEmail_keyedByTheNormalisedAddress() {
        messenger.send(READY, List.of(emailRecipient("c1", "Anna@Client.example"), emailRecipient(null, " anna@client.example ")));

        verify(repository, times(1)).claim(anyString(), eq("ws"), eq("t1"), eq("c1"), eq("anna@client.example"),
                eq("EMAIL"), eq("READY_FOR_REVIEW"), eq("ready:t1:1"), any());
        verify(email, times(1)).deliver(any(), any(), any(), any());
    }

    @Test
    void anAlreadyClaimedDelivery_isNotSentAgain() {
        when(repository.claim(anyString(), anyString(), any(), any(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(0);
        messenger.send(READY, List.of(emailRecipient("c1", "anna@client.example")));
        verify(email, never()).deliver(any(), any(), any(), any());
        verify(repository, never()).finish(anyString(), anyString(), any());
    }

    @Test
    void aFailingChannel_isRecordedFailed_theOthersStillGo_andNothingIsThrown() {
        when(email.deliver(any(), any(), any(), any())).thenThrow(new IllegalStateException("resend down"));
        ClientRecipient both = ClientRecipient.builder().contactId("c1").name("Anna").email("anna@client.example")
                .slackWebhookUrl("https://hooks.slack.com/services/T/B/X").unsubscribeUrl("u")
                .channels(Set.of(ClientChannel.EMAIL, ClientChannel.SLACK)).build();

        assertDoesNotThrow(() -> messenger.send(READY, List.of(both)));

        ArgumentCaptor<String> statuses = ArgumentCaptor.forClass(String.class);
        verify(repository, times(2)).finish(anyString(), statuses.capture(), any());
        assertEquals(List.of("FAILED", "MOCKED"), statuses.getAllValues());
        verify(repository).finish(anyString(), eq("FAILED"), eq("IllegalStateException"));
        // Slack is keyed by the contact, never by the (secret) webhook URL.
        verify(repository).claim(anyString(), eq("ws"), eq("t1"), eq("c1"), eq("c1"), eq("SLACK"), anyString(),
                anyString(), any());
    }

    @Test
    void aClaimThatFails_skipsOnlyThatDelivery_theNextPersonStillGets_theirs() {
        when(repository.claim(anyString(), anyString(), any(), any(), eq("anna@client.example"), anyString(), anyString(),
                anyString(), any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException("fk"));

        assertDoesNotThrow(() -> messenger.send(READY, List.of(emailRecipient("c1", "anna@client.example"),
                emailRecipient("c2", "bob@client.example"))));

        verify(email, times(1)).deliver(any(), any(), any(), any());
        verify(repository, times(1)).finish(anyString(), eq("MOCKED"), isNull());
    }

    @Test
    void aMessageWithoutEventKey_sendsNothing() {
        messenger.send(READY.toBuilder().eventKey(null).build(), List.of(emailRecipient("c1", "a@b.example")));
        verify(repository, never()).claim(anyString(), anyString(), any(), any(), anyString(), anyString(), anyString(),
                anyString(), any());
    }

    @Test
    void theAgencyFromTheWorkspace_speaksWhenTheMessageNamesNoOne() {
        messenger.send(READY, List.of(emailRecipient("c1", "a@b.example")));
        ArgumentCaptor<ClientMessageTexts.Rendered> content = ArgumentCaptor.forClass(ClientMessageTexts.Rendered.class);
        verify(email).deliver(any(), any(), content.capture(), any());
        assertEquals("Northstar Studio shared a new version of \"Spring teaser\" with you.",
                content.getValue().paragraphs().get(1));
    }

    @Test
    void aChannelWithoutItsAddress_isNotAttempted() {
        ClientRecipient noAddress = ClientRecipient.builder().contactId("c1").name("Anna")
                .channels(Set.of(ClientChannel.EMAIL, ClientChannel.SLACK)).build();
        messenger.send(READY, List.of(noAddress));
        verify(repository, never()).claim(anyString(), anyString(), any(), any(), anyString(), anyString(), anyString(),
                anyString(), any());
        verify(email, never()).deliver(any(), any(), any(), any());
        verify(slack, never()).deliver(any(), isNull(), any(), any());
    }
}
