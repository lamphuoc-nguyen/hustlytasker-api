package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientMessenger;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;

import java.util.List;

/**
 * W5-C — the INVITE messages of one invite request, off the request thread: up to 20 contacts × 3 channels, each a remote
 * call with its own timeout, are not worth holding the admin's click. Called from the invite transaction's
 * {@code afterCommit}, so a rolled-back invite never messages anyone. Not persisted in the event registry on purpose: a
 * recipient carries the personal link and the Slack webhook, which must never be written to {@code event_publication}.
 */
@Component
@RequiredArgsConstructor
public class ClientInviteMessageDispatcher {

    private final ClientMessenger clientMessenger;

    public record InviteMessage(ClientMessage message, ClientRecipient recipient) {
    }

    @Async
    public void dispatch(List<InviteMessage> messages) {
        for (InviteMessage m : messages) {
            clientMessenger.send(m.message(), List.of(m.recipient()));
        }
    }
}
