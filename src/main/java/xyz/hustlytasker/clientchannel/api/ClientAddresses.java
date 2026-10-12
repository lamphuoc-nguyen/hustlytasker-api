package xyz.hustlytasker.clientchannel.api;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * W5-C — the address rules every channel and the contact directory share, in one place: what a valid E.164 phone and a
 * callable Slack webhook are, and how an email is normalised (the delivery log's "same person" key).
 */
public final class ClientAddresses {

    /** E.164: '+', a non-zero country digit, 7–15 digits in all. */
    private static final Pattern E164 = Pattern.compile("^\\+[1-9][0-9]{6,14}$");

    /** Spaces, dots, dashes and brackets people type inside a phone number. */
    private static final Pattern PHONE_DECORATION = Pattern.compile("[\\s.\\-()]");

    /** {@code /services/T…/B…/secret} — Slack's incoming-webhook path shape. */
    private static final Pattern SLACK_WEBHOOK_PATH = Pattern.compile("^/services/[A-Za-z0-9]+/[A-Za-z0-9]+/[A-Za-z0-9]+$");

    /** Plain {@code local@domain.tld}: enough to refuse typos, not an RFC 5322 parser. */
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private ClientAddresses() {
    }

    /** {@code "+84 90-123 (4567)"} -> {@code "+84901234567"}; {@code null} when it is not E.164 after that. */
    public static String normalizePhone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String compact = PHONE_DECORATION.matcher(raw.trim()).replaceAll("");
        return E164.matcher(compact).matches() ? compact : null;
    }

    /** Trimmed + lower-cased; {@code null} when blank or not an email. */
    public static String normalizeEmail(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String email = raw.trim().toLowerCase(Locale.ROOT);
        return email.length() <= 254 && EMAIL.matcher(email).matches() ? email : null;
    }

    /**
     * SSRF guard for an agency-typed URL the server will POST to: https, host exactly {@code hooks.slack.com}, no user
     * info, no port, path {@code /services/…/…/…}, no query or fragment. Anything else is refused.
     */
    public static boolean isSlackWebhook(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 300) {
            return false;
        }
        try {
            URI uri = new URI(raw.trim());
            return "https".equals(uri.getScheme())
                    && "hooks.slack.com".equals(uri.getHost())
                    && uri.getRawUserInfo() == null
                    && uri.getPort() == -1
                    && uri.getRawQuery() == null
                    && uri.getRawFragment() == null
                    && uri.getRawPath() != null
                    && SLACK_WEBHOOK_PATH.matcher(uri.getRawPath()).matches();
        } catch (Exception e) {
            return false;
        }
    }
}
