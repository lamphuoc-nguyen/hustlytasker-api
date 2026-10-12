package xyz.hustlytasker.crm.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.clientchannel.api.ClientAddresses;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.crm.entity.ClientContact;
import xyz.hustlytasker.crm.entity.ClientInvite;
import xyz.hustlytasker.integration.service.TokenEncryptionService;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Set;

/**
 * W5-C — the secrets of a contact and its invites, in one place: personal-link tokens (generate, hash, encrypt, rebuild),
 * the Slack webhook (encrypt / decrypt), the public URLs, and a contact turned into a {@link ClientRecipient}.
 *
 * <p><b>Personal-link token: random + sha256 lookup + AES-GCM copy</b>, rather than an HMAC-signed token
 * ({@code OAuthStateSigner} style). The link's authority is a 256-bit random secret, so (a) a leaked encryption key alone
 * forges nothing — with HMAC it would mint a valid link for any invite id, and ids are visible to staff; (b) a leaked
 * database alone gives no link — only a hash and a ciphertext; (c) rotating the key never kills links already sitting in
 * clients' inboxes — lookup is by hash; only REBUILDING the link for a new message needs the key (a link that cannot be
 * rebuilt is left out of that message, and logged). Revocation is a row flag either way.
 */
@Slf4j
@Component
public class ClientContactLinks {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final TokenEncryptionService encryption;
    private final String portalBaseUrl;

    public ClientContactLinks(TokenEncryptionService encryption,
                              @Value("${app.review.client-portal-base-url:http://localhost:3000}") String portalBaseUrl) {
        this.encryption = encryption;
        this.portalBaseUrl = portalBaseUrl.endsWith("/") ? portalBaseUrl.substring(0, portalBaseUrl.length() - 1)
                : portalBaseUrl;
    }

    /** 256-bit random, base64url (43 chars) — short enough for a WhatsApp/Slack line, safe in a URL path. */
    public static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not found", e);
        }
    }

    public String encrypt(String secret) {
        return encryption.encryptToken(secret);
    }

    /** FE route {@code /r/i/{token}}. */
    public String personalLink(String token) {
        return portalBaseUrl + "/r/i/" + token;
    }

    /** FE route {@code /r/contact-unsubscribe?token=…} (calls {@code /api/v1/client-contacts/unsubscribe}). */
    public String unsubscribeUrl(ClientContact contact) {
        return portalBaseUrl + "/r/contact-unsubscribe?token=" + contact.getEmailUnsubscribeToken();
    }

    /** The invite's personal link, rebuilt from its ciphertext; {@code null} (logged) when it cannot be. */
    public String personalLink(ClientInvite invite) {
        try {
            String token = encryption.decryptToken(invite.getTokenEncrypted());
            return token == null ? null : personalLink(token);
        } catch (RuntimeException e) {
            log.error("W5-C: personal link of inviteId={} cannot be rebuilt (encryption key changed?)", invite.getId());
            return null;
        }
    }

    /** The decrypted webhook, or {@code null} (logged) — a contact whose webhook cannot be read is not messaged on Slack. */
    public String slackWebhook(ClientContact contact) {
        if (contact.getSlackWebhookEncrypted() == null) {
            return null;
        }
        try {
            String url = encryption.decryptToken(contact.getSlackWebhookEncrypted());
            return ClientAddresses.isSlackWebhook(url) ? url : null;
        } catch (RuntimeException e) {
            log.error("W5-C: Slack webhook of contactId={} cannot be decrypted", contact.getId());
            return null;
        }
    }

    /** The channels the agency enabled AND that have an address; email minus an opted-out address. */
    public static Set<ClientChannel> channels(ClientContact contact) {
        Set<ClientChannel> channels = EnumSet.noneOf(ClientChannel.class);
        if (contact.isEmailEnabled() && contact.getEmail() != null && contact.getEmailUnsubscribedAt() == null) {
            channels.add(ClientChannel.EMAIL);
        }
        if (contact.isWhatsappEnabled() && contact.getPhoneE164() != null) {
            channels.add(ClientChannel.WHATSAPP);
        }
        if (contact.isSlackEnabled() && contact.getSlackWebhookEncrypted() != null) {
            channels.add(ClientChannel.SLACK);
        }
        return channels;
    }

    /** A contact as a message recipient, with {@code personalLink} (rebuilt by the caller) and its unsubscribe link. */
    public ClientRecipient recipient(ClientContact contact, String personalLink) {
        Set<ClientChannel> channels = channels(contact);
        String webhook = channels.contains(ClientChannel.SLACK) ? slackWebhook(contact) : null;
        if (webhook == null) {
            channels.remove(ClientChannel.SLACK);
        }
        return ClientRecipient.builder()
                .contactId(contact.getId())
                .name(contact.getName())
                .email(contact.getEmail())
                .phoneE164(contact.getPhoneE164())
                .slackWebhookUrl(webhook)
                .channels(channels)
                .personalLink(personalLink)
                .unsubscribeUrl(unsubscribeUrl(contact))
                .build();
    }
}
