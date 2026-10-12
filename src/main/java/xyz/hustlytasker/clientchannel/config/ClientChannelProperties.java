package xyz.hustlytasker.clientchannel.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * W5-C — {@code app.client-channels.*} (application.yml / -local / -prod). Email has no block here: it follows the
 * existing {@code app.email.mock} / Resend settings.
 *
 * <p><b>Safe by default</b>: both mocks default to {@code true} in code, the local profile (which every test runs) pins
 * them to {@code true} with no environment override, and prod keeps WhatsApp mocked until the owner provides the Meta
 * keys ({@code WHATSAPP_MOCK=false} + {@code WHATSAPP_PHONE_NUMBER_ID} + {@code WHATSAPP_ACCESS_TOKEN}). Pinned by
 * {@code ProdProfileSafeDefaultsTest}.
 */
@Component
@ConfigurationProperties(prefix = "app.client-channels")
@Getter
@Setter
public class ClientChannelProperties {

    /** Connect timeout of the WhatsApp / Slack calls. Short: a client message is never worth holding a thread. */
    private int connectTimeoutSeconds = 3;

    /** Read timeout of the WhatsApp / Slack calls. */
    private int readTimeoutSeconds = 5;

    private WhatsApp whatsapp = new WhatsApp();
    private Slack slack = new Slack();

    @Getter
    @Setter
    public static class WhatsApp {

        /** true = log "[WHATSAPP MOCK]" + the payload (secrets masked) and record MOCKED; nothing is sent. */
        private boolean mock = true;

        /** Meta "phone number ID" of the sending business number (not the number itself). */
        private String phoneNumberId = "";

        /** Meta system-user access token. Never logged. */
        private String accessToken = "";

        /** Graph API version path segment, e.g. {@code v23.0}. */
        private String apiVersion = "v23.0";

        /** Template language code, the one the templates were approved in. */
        private String language = "en";

        /**
         * Graph API host. Overridable ONLY so a test can point at a local stub — never from user input; the real value is
         * the default (same rule as {@code app.integration.google.*-base-url}).
         */
        private String baseUrl = "https://graph.facebook.com";

        /**
         * Approved template name per message kind, keyed by {@code ClientMessageKind.configKey()}
         * ({@code invite}, {@code ready-for-review}, ...). A kind without a template is SKIPPED on WhatsApp.
         */
        private Map<String, String> templates = new LinkedHashMap<>(Map.of(
                "invite", "velox_client_invite",
                "ready-for-review", "velox_ready_for_review",
                "feedback-received", "velox_feedback_received",
                "feedback-sent-to-team", "velox_feedback_sent_to_team",
                "approval-recorded", "velox_approval_recorded",
                "revised-pending-approval", "velox_revised_pending_approval",
                "completed", "velox_task_completed"));
    }

    @Getter
    @Setter
    public static class Slack {

        /** true = log "[SLACK MOCK]" + the text (link masked) and record MOCKED; the webhook is never called. */
        private boolean mock = true;
    }
}
