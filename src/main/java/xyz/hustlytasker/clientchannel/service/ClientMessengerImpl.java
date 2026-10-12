package xyz.hustlytasker.clientchannel.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.auth.service.MailBrand;
import xyz.hustlytasker.billing.service.AgencyBrand;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import xyz.hustlytasker.clientchannel.api.ClientAddresses;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.clientchannel.api.ClientMessenger;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.channel.ClientChannelSender;
import xyz.hustlytasker.clientchannel.content.ClientMessageTexts;
import xyz.hustlytasker.clientchannel.entity.ClientDeliveryStatus;
import xyz.hustlytasker.clientchannel.repository.ClientMessageDeliveryRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * W5-C — see {@link ClientMessenger}. For every (recipient, channel): compute the "same person" key, claim the delivery
 * row (INSERT … ON CONFLICT DO NOTHING, own transaction), call the channel, record the outcome (own transaction). Each
 * write is REQUIRES_NEW: the caller's transaction (if any) is finished or not ours, and one recipient's failed write must
 * not roll back another's row.
 */
@Slf4j
@Service
public class ClientMessengerImpl implements ClientMessenger {

    private static final String FALLBACK_SPEAKER = "Your production team";

    private final Map<ClientChannel, ClientChannelSender> senders = new EnumMap<>(ClientChannel.class);
    private final ClientMessageDeliveryRepository deliveryRepository;
    private final AgencyBrandService agencyBrandService;
    private final TransactionTemplate newTransaction;
    private final Clock clock;

    public ClientMessengerImpl(List<ClientChannelSender> senders,
                               ClientMessageDeliveryRepository deliveryRepository,
                               AgencyBrandService agencyBrandService,
                               PlatformTransactionManager transactionManager,
                               Clock clock) {
        for (ClientChannelSender sender : senders) {
            this.senders.put(sender.channel(), sender);
        }
        this.deliveryRepository = deliveryRepository;
        this.agencyBrandService = agencyBrandService;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    @Override
    public void send(ClientMessage message, Collection<ClientRecipient> recipients) {
        try {
            deliver(message, recipients);
        } catch (RuntimeException e) {
            // §15: a client message never breaks anything — not even a bug in this class.
            log.error("W5-C: client message kind={} taskId={} could not be delivered",
                    message == null ? null : message.kind(), message == null ? null : message.taskId(), e);
        }
    }

    @Override
    public void sendAfterCommit(ClientMessage message, Collection<ClientRecipient> recipients) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            send(message, recipients);
            return;
        }
        List<ClientRecipient> copy = recipients == null ? List.of() : recipients.stream().filter(Objects::nonNull).toList();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                send(message, copy);
            }
        });
    }

    private void deliver(ClientMessage message, Collection<ClientRecipient> recipients) {
        if (recipients == null || recipients.isEmpty()) {
            return;
        }
        if (message == null || message.kind() == null || blank(message.workspaceId()) || blank(message.eventKey())) {
            log.error("W5-C: client message refused — kind, workspaceId and eventKey are required (kind={}, taskId={})",
                    message == null ? null : message.kind(), message == null ? null : message.taskId());
            return;
        }
        if (message.kind() == ClientMessageKind.FEEDBACK_SENT_TO_TEAM && message.at() == null) {
            log.warn("W5-C: FEEDBACK_SENT_TO_TEAM without its time, taskId={} — sent without it", message.taskId());
        }
        if (message.clientLabel() != null && ClientMessageTexts.safeClientLabel(message.clientLabel()) == null) {
            // Not a client label (an internal status passed by mistake): the renderer drops it; say so for the fix.
            log.warn("W5-C: non-client label dropped from a {} message, taskId={}", message.kind(), message.taskId());
        }

        AgencyBrand agency = agencyOf(message.workspaceId());
        MailBrand mailBrand = agency.toMailBrand();
        String speaker = !blank(message.brandDisplayName()) ? message.brandDisplayName()
                : !blank(agency.agencyName()) ? agency.agencyName() : FALLBACK_SPEAKER;

        Set<String> seen = new HashSet<>();
        for (ClientRecipient recipient : recipients) {
            if (recipient == null) {
                continue;
            }
            ClientMessageTexts.Rendered content = null;
            for (ClientChannel channel : ClientChannel.values()) {
                if (!recipient.wants(channel)) {
                    continue;
                }
                String key = recipientKey(channel, recipient);
                if (key == null || !seen.add(channel + "|" + key)) {
                    continue; // no address on this channel, or the same person twice in this call
                }
                if (content == null) {
                    content = ClientMessageTexts.render(message, recipient, speaker);
                }
                deliverOne(message, recipient, channel, key, content, mailBrand);
            }
        }
    }

    private void deliverOne(ClientMessage message, ClientRecipient recipient, ClientChannel channel, String key,
                            ClientMessageTexts.Rendered content, MailBrand mailBrand) {
        String id = UUID.randomUUID().toString();
        Integer claimed;
        try {
            claimed = newTransaction.execute(status -> deliveryRepository.claim(id, message.workspaceId(),
                    message.taskId(), recipient.contactId(), key, channel.name(), message.kind().name(),
                    message.eventKey(), LocalDateTime.now(clock)));
        } catch (RuntimeException e) {
            // No claim, no send (at most once) — but only THIS delivery is lost: a database hiccup or a task deleted
            // meanwhile (FK) must not stop the other people and channels of the same message.
            log.error("W5-C: {} {} for taskId={} could not be claimed — not sent", channel, message.kind(),
                    message.taskId(), e);
            return;
        }
        if (claimed == null || claimed == 0) {
            log.debug("W5-C: {} {} already delivered for event {}", channel, message.kind(), message.eventKey());
            return;
        }
        ClientChannelSender.Outcome outcome;
        ClientChannelSender sender = senders.get(channel);
        if (sender == null) {
            outcome = ClientChannelSender.Outcome.skipped("channel not available");
        } else {
            try {
                outcome = sender.deliver(message, recipient, content, mailBrand);
            } catch (Exception e) {
                outcome = ClientChannelSender.Outcome.failed(ClientChannelSender.Outcome.safeError(e));
            }
        }
        if (outcome.status() == ClientDeliveryStatus.FAILED) {
            log.error("W5-C: {} {} to contactId={} failed for taskId={}: {}", channel, message.kind(),
                    recipient.contactId(), message.taskId(), outcome.error());
        }
        ClientChannelSender.Outcome finalOutcome = outcome;
        try {
            newTransaction.executeWithoutResult(status ->
                    deliveryRepository.finish(id, finalOutcome.status().name(), finalOutcome.error()));
        } catch (RuntimeException e) {
            log.error("W5-C: delivery {} outcome {} could not be recorded", id, finalOutcome.status(), e);
        }
    }

    /**
     * Who counts as "the same person" on a channel: the normalised email, the E.164 phone, the contact (Slack — the
     * webhook URL itself is a secret and is never stored; a bare webhook without a contact is keyed by its hash).
     */
    static String recipientKey(ClientChannel channel, ClientRecipient recipient) {
        return switch (channel) {
            case EMAIL -> ClientAddresses.normalizeEmail(recipient.email());
            case WHATSAPP -> ClientAddresses.normalizePhone(recipient.phoneE164());
            case SLACK -> blank(recipient.slackWebhookUrl()) ? null
                    : recipient.contactId() != null ? recipient.contactId() : "webhook:" + sha256(recipient.slackWebhookUrl());
        };
    }

    private AgencyBrand agencyOf(String workspaceId) {
        try {
            AgencyBrand brand = agencyBrandService.forWorkspace(workspaceId);
            return brand == null ? AgencyBrand.unknown() : brand;
        } catch (RuntimeException e) {
            log.warn("W5-C: agency brand unavailable for workspaceId={} — product sender used", workspaceId, e);
            return AgencyBrand.unknown();
        }
    }

    private static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.trim().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 32);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
