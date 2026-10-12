package xyz.hustlytasker.clientchannel;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.clientchannel.api.ClientAddresses;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** W5-C — the shared address rules: E.164 phones, emails, and the Slack-webhook SSRF guard. */
class ClientAddressesTest {

    @Test
    void phone_normalisedToE164_orRefused() {
        assertEquals("+84901234567", ClientAddresses.normalizePhone(" +84 90-123 (4567) "));
        assertEquals("+14155550123", ClientAddresses.normalizePhone("+1.415.555.0123"));
        for (String bad : List.of("0901234567", "84901234567", "+0901234567", "+84 90x1234567", "+123456",
                "+1234567890123456", "++84901234567")) {
            assertNull(ClientAddresses.normalizePhone(bad), bad);
        }
        assertNull(ClientAddresses.normalizePhone("   "));
    }

    @Test
    void email_lowerCasedOrRefused() {
        assertEquals("anna@client.example", ClientAddresses.normalizeEmail("  Anna@Client.Example "));
        for (String bad : List.of("anna", "anna@", "@client.example", "anna@client", "an na@client.example")) {
            assertNull(ClientAddresses.normalizeEmail(bad), bad);
        }
    }

    @Test
    void slackWebhook_onlyHttpsHooksSlackComServices() {
        assertTrue(ClientAddresses.isSlackWebhook("https://hooks.slack.com/services/T000/B000/XXXXabcd"));
        for (String bad : List.of(
                "http://hooks.slack.com/services/T000/B000/XXXX",           // not https
                "https://hooks.slack.com.evil.example/services/T/B/X",     // look-alike host
                "https://evil.example/services/T000/B000/XXXX",            // other host
                "https://hooks.slack.com@evil.example/services/T/B/X",     // userinfo trick
                "https://user@hooks.slack.com/services/T000/B000/XXXX",    // userinfo
                "https://hooks.slack.com:8443/services/T000/B000/XXXX",    // port
                "https://hooks.slack.com/services/T000/B000/XXXX?x=1",     // query
                "https://hooks.slack.com/services/T000/B000/XXXX#f",       // fragment
                "https://hooks.slack.com/workflows/T000/A000/1/abc",       // not an incoming webhook
                "https://hooks.slack.com/services/../../api/x",            // traversal
                "https://169.254.169.254/latest/meta-data",                // metadata service
                "file:///etc/passwd",
                "not a url")) {
            assertFalse(ClientAddresses.isSlackWebhook(bad), bad);
        }
    }
}
