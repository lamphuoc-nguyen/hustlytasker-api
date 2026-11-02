package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.clientchannel.api.ClientAddresses;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.api.ClientRecipientDirectory;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.event.ClientDecisionEvent;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.GuestSubscriptionService;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Status automation v2 §11, client column (W5-D) — WHO a client message goes to. Three sources, each person once:
 * <ol>
 *   <li>the task's LIVE invited contacts ({@code crm}, asked through {@link ClientRecipientDirectory}): their personal link
 *       and every channel the agency enabled for them;</li>
 *   <li>the verified, not-unsubscribed {@code GuestSubscription} emails of the task's cuts (A11 — the {@code /r/}
 *       subscribers of before W5): email only, each with its own unsubscribe link;</li>
 *   <li>for a portal decision, the portal link's verified notify email: email only, the portal's unsubscribe link.</li>
 * </ol>
 *
 * <p><b>De-duplicated by normalised email; a contact wins over a bare address.</b> A subscriber (or a portal address) whose
 * email is a live contact's is that contact: the contact's settings decide — their name, their personal link, their
 * unsubscribe link, and no email at all when the agency did not enable email for them or they opted out. Without that,
 * a contact who opted out of email would still be mailed through an old {@code /r/} subscription.
 *
 * <p><b>The client who acted</b> (Request changes / Approve, or the comments T2 sent on) is resolved from what the review
 * link knows: a guest session opened through a personal link is that contact, on all their channels; a typed-name guest is
 * reached by EMAIL only — a live contact's address follows that contact's email settings, a verified subscriber is mailed
 * as one, and otherwise the confirmation is the TRANSACTIONAL email of §11 / AC31 to the typed address, provided that
 * address has a (pending) subscription on the task's cuts and never unsubscribed
 * ({@link GuestSubscriptionService#decisionConfirmationRecipient}, W5 review fix). Decisions stopped creating those rows,
 * so a guest who gave only a name hears nothing: only rows from before remain.
 * That one email is no consent to updates: new versions and completion still go to verified subscribers only (A11/A12).
 * A T2 commenter who never decided has no such row and is not written to (open point for the owner).
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ClientMessageAudience {

    private final ClientRecipientDirectory directory;
    private final GuestSubscriptionService guestSubscriptionService;
    private final ReviewAssetRepository assetRepository;
    private final ShareLinkRepository shareLinkRepository;
    private final ReviewProperties reviewProperties;
    private final Clock clock;

    /** Everyone who follows the task: its live contacts, then the subscribers of {@code assetIds} (contact wins). */
    List<ClientRecipient> everyone(String taskId, Collection<String> assetIds, String reviewLink) {
        List<ClientRecipient> contacts = directory.recipientsForTask(taskId);
        Set<String> contactEmails = emailsOf(contacts);
        List<ClientRecipient> out = new ArrayList<>(contacts);
        for (ClientRecipient subscriber : guestSubscriptionService.subscribersOf(assetIds, reviewLink)) {
            if (!contactEmails.contains(ClientAddresses.normalizeEmail(subscriber.email()))) {
                out.add(subscriber);
            }
        }
        return out;
    }

    /**
     * The client(s) a decision speaks for — the one who pressed the button on {@code /r/}, or every client whose comments
     * T2 sent on — each once: the contact behind a personal-link session on all their channels; a typed-name guest by email
     * only, at a live contact's address (that contact's email settings), a verified subscription of {@code assetIds}, or
     * else the address their decision subscribed (pending, not unsubscribed) — the transactional confirmation.
     */
    List<ClientRecipient> actors(String taskId, Collection<ClientDecisionEvent.Client> clients,
                                 Collection<String> assetIds, String reviewLink) {
        if (clients == null || clients.isEmpty()) {
            return List.of();
        }
        List<ClientRecipient> viaSession = new ArrayList<>();
        Set<String> contactIds = new HashSet<>();
        List<String> bareEmails = new ArrayList<>();
        for (ClientDecisionEvent.Client client : clients) {
            if (client == null) {
                continue;
            }
            Optional<ClientRecipient> contact = client.guestSessionId() == null ? Optional.empty()
                    : directory.recipientForGuestSession(client.guestSessionId());
            if (contact.isPresent()) {
                if (contact.get().contactId() == null || contactIds.add(contact.get().contactId())) {
                    viaSession.add(contact.get());
                }
            } else {
                String email = ClientAddresses.normalizeEmail(client.email());
                if (email != null && !bareEmails.contains(email)) {
                    bareEmails.add(email);
                }
            }
        }
        List<ClientRecipient> out = new ArrayList<>(viaSession);
        if (bareEmails.isEmpty()) {
            return out;
        }
        Set<String> taken = emailsOf(viaSession);
        List<ClientRecipient> contacts = directory.recipientsForTask(taskId);
        List<ClientRecipient> subscribers = guestSubscriptionService.subscribersOf(assetIds, reviewLink);
        for (String email : bareEmails) {
            if (taken.contains(email)) {
                continue; // the same person also acted through their personal link: already on the list
            }
            Optional<ClientRecipient> recipient = byEmail(email, contacts, subscribers);
            if (recipient.isEmpty() && !isContactEmail(email, contacts)) {
                // Neither a contact (whose settings would decide) nor a verified subscriber: the confirmation of their own
                // decision, to the address that already got its PIN email (§11 client column, AC31).
                recipient = guestSubscriptionService.decisionConfirmationRecipient(email, assetIds, reviewLink);
            }
            recipient.ifPresent(out::add);
        }
        return out;
    }

    /** The portal's client: its verified notify email, as that contact when it is one (contact wins), else email only. */
    List<ClientRecipient> portalClient(String taskId, String notifyEmail, String unsubscribeUrl) {
        String email = ClientAddresses.normalizeEmail(notifyEmail);
        if (email == null) {
            return List.of();
        }
        ClientRecipient bare = ClientRecipient.emailOnly(null, email, null, unsubscribeUrl);
        return byEmail(email, directory.recipientsForTask(taskId), List.of(bare)).map(List::of).orElse(List.of());
    }

    /** The task's live cuts (outputs) — whose subscribers hear about the task as a whole. */
    List<String> liveCuts(String workspaceId, String taskId) {
        return assetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(List.of(workspaceId), List.of(taskId))
                .stream().map(ReviewAsset::getId).toList();
    }

    /** {@code cuts} plus {@code also} (the decided cut — kept even when it was binned since), in order, once each. */
    static List<String> plus(List<String> cuts, String also) {
        LinkedHashSet<String> all = new LinkedHashSet<>(cuts);
        if (also != null) {
            all.add(also);
        }
        return List.copyOf(all);
    }

    /**
     * The {@code /r/} link a message without a personal link opens: {@code preferredShareLinkId} (the link the client
     * decided through) while it is live, else the task's live client link; {@code null} when there is none — a revoked
     * link would be a dead door, and a contact's personal link always lands on whatever is current.
     */
    String reviewLinkOf(String workspaceId, String taskId, String preferredShareLinkId) {
        LocalDateTime now = LocalDateTime.now(clock);
        if (preferredShareLinkId != null) {
            Optional<ShareLink> preferred = shareLinkRepository.findById(preferredShareLinkId)
                    .filter(l -> Objects.equals(workspaceId, l.getWorkspaceId()) && live(l, now));
            if (preferred.isPresent()) {
                return reviewLink(preferred.get().getSlug());
            }
        }
        return shareLinkRepository.findByWorkspaceIdAndTaskIdAndNameAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(
                        workspaceId, taskId, SharesServiceImpl.PRIMARY_SHARE_NAME).stream()
                .filter(l -> live(l, now))
                .findFirst()
                .map(l -> reviewLink(l.getSlug()))
                .orElse(null);
    }

    String reviewLink(String slug) {
        return slug == null || slug.isBlank() ? null : reviewProperties.getClientPortalBaseUrl() + "/r/" + slug;
    }

    // ================================================================================ helpers

    /**
     * A bare address as a recipient: a live contact with that email wins — on EMAIL only (a bare identity is an email, not
     * the contact's other channels), and only when the contact may be emailed; otherwise the first {@code fallbacks} entry
     * with that email.
     */
    private static Optional<ClientRecipient> byEmail(String email, List<ClientRecipient> contacts,
                                                     List<ClientRecipient> fallbacks) {
        for (ClientRecipient contact : contacts) {
            if (email.equals(ClientAddresses.normalizeEmail(contact.email()))) {
                return contact.wants(ClientChannel.EMAIL)
                        ? Optional.of(contact.toBuilder().channels(Set.of(ClientChannel.EMAIL)).build())
                        : Optional.empty();
            }
        }
        return fallbacks.stream().filter(r -> email.equals(ClientAddresses.normalizeEmail(r.email()))).findFirst();
    }

    private static boolean isContactEmail(String email, List<ClientRecipient> contacts) {
        return contacts.stream().anyMatch(c -> email.equals(ClientAddresses.normalizeEmail(c.email())));
    }

    private static Set<String> emailsOf(List<ClientRecipient> recipients) {
        Set<String> emails = new HashSet<>();
        for (ClientRecipient recipient : recipients) {
            String email = ClientAddresses.normalizeEmail(recipient.email());
            if (email != null) {
                emails.add(email);
            }
        }
        return emails;
    }

    private static boolean live(ShareLink link, LocalDateTime now) {
        return link.getRevokedAt() == null && !SharesServiceImpl.expired(link, now);
    }
}
