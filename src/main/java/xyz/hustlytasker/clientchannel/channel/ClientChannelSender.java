package xyz.hustlytasker.clientchannel.channel;

import xyz.hustlytasker.auth.service.MailBrand;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.content.ClientMessageTexts;
import xyz.hustlytasker.clientchannel.entity.ClientDeliveryStatus;

/**
 * W5-C — one channel adapter. Called by the messenger AFTER it claimed the delivery row; returns the outcome to record.
 * May throw: the messenger records an exception as {@code FAILED} with {@link Outcome#safeError} of it.
 */
public interface ClientChannelSender {

    ClientChannel channel();

    Outcome deliver(ClientMessage message, ClientRecipient recipient, ClientMessageTexts.Rendered content, MailBrand brand);

    /** @param error short, secret-free reason (never a webhook URL, token or link) */
    record Outcome(ClientDeliveryStatus status, String error) {

        public static Outcome sent() {
            return new Outcome(ClientDeliveryStatus.SENT, null);
        }

        public static Outcome mocked() {
            return new Outcome(ClientDeliveryStatus.MOCKED, null);
        }

        public static Outcome skipped(String reason) {
            return new Outcome(ClientDeliveryStatus.SKIPPED, reason);
        }

        public static Outcome failed(String reason) {
            return new Outcome(ClientDeliveryStatus.FAILED, reason);
        }

        /**
         * What may be stored about a failure: the provider's HTTP status and (truncated) error body, else only the
         * exception type. Never {@code getMessage()} of an I/O error — Spring puts the request URL in it, and a Slack
         * webhook URL is the secret.
         */
        public static String safeError(Throwable e) {
            if (e instanceof org.springframework.web.client.RestClientResponseException http) {
                String body = http.getResponseBodyAsString();
                if (body.length() > 300) {
                    body = body.substring(0, 300) + "…";
                }
                return "HTTP " + http.getStatusCode().value() + (body.isBlank() ? "" : ": " + body);
            }
            if (e instanceof xyz.hustlytasker.auth.service.EmailDeliveryException) {
                // Written for logs on purpose (type, recipient, provider status/body) — no subject, body or link.
                return truncate(e.getMessage());
            }
            return e.getClass().getSimpleName();
        }

        private static String truncate(String value) {
            if (value == null) {
                return null;
            }
            return value.length() <= 300 ? value : value.substring(0, 300) + "…";
        }
    }
}
