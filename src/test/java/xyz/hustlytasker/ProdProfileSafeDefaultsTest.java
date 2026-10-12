package xyz.hustlytasker;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-09-11 — ghim các mặc định "quên cấu hình thì ồn ào" của môi trường prod. Không test nào khác chạm được chúng:
 * cả suite chạy ở profile {@code local} (không test nào khai {@code @ActiveProfiles}), nên một lần sửa
 * {@code application-prod.yml} hay {@code Dockerfile} vô ý chỉ lộ ra trên VPS.
 *
 * <p>Placeholder chỉ được resolve từ CHÍNH file yml, không từ biến môi trường của máy chạy test — tức đây là giá trị
 * prod nhận được khi {@code .env} KHÔNG có dòng tương ứng, bất kể CI hay máy dev đang export gì.
 */
class ProdProfileSafeDefaultsTest {

    private static List<PropertySource<?>> prodYml;
    private static Binder prodBinder;

    @BeforeAll
    static void loadProdYml() throws IOException {
        prodYml = new YamlPropertySourceLoader().load("application-prod", new ClassPathResource("application-prod.yml"));
        prodBinder = new Binder(ConfigurationPropertySources.from(prodYml), new PropertySourcesPlaceholdersResolver(prodYml));
    }

    private static boolean bindBoolean(String key) {
        return prodBinder.bind(key, Boolean.class)
                .orElseThrow(() -> new AssertionError(key + " không có trong application-prod.yml"));
    }

    @Test
    void billingFallsBackToTheRealGatewayWhenBillingMockIsMissing() {
        assertFalse(bindBoolean("app.billing.mock"));
    }

    @Test
    void fakeGatewayWebhooksAreHardDisabledWithNoEnvOverride() {
        assertFalse(bindBoolean("app.billing.fake-webhooks-enabled"));
        Object raw = prodYml.getFirst().getProperty("app.billing.fake-webhooks-enabled");
        assertFalse(String.valueOf(raw).contains("${"), "không được mở cửa qua biến môi trường: " + raw);
    }

    // QA VQ-09: a sign-in ends 30 days after the real login when JWT_ABSOLUTE_SESSION_DAYS is not set.
    @Test
    void absoluteSessionCapDefaultsToThirtyDays() {
        assertEquals(30, prodBinder.bind("app.jwt.absolute-session-days", Integer.class)
                .orElseThrow(() -> new AssertionError("app.jwt.absolute-session-days không có trong application-prod.yml")));
    }

    @Test
    void mediaFallsBackToRealStorageWhenMediaMockIsMissing() {
        assertFalse(bindBoolean("app.media.mock"));
    }

    // W5-C: WhatsApp stays mocked in prod until the owner provides the Meta keys (WHATSAPP_MOCK=false + the two ids).
    @Test
    void whatsappStaysMockedWhenWhatsappMockIsMissing() {
        assertTrue(bindBoolean("app.client-channels.whatsapp.mock"));
    }

    // W5-C: a client's Slack webhook is called for real in prod unless SLACK_MOCK says otherwise.
    @Test
    void slackFallsBackToRealWebhooksWhenSlackMockIsMissing() {
        assertFalse(bindBoolean("app.client-channels.slack.mock"));
    }

    // W5-C safety: the local profile — which every test runs — pins both client-channel mocks to a literal true. No
    // environment variable can make a local run or a test call graph.facebook.com or hooks.slack.com.
    @Test
    void localProfilePinsClientChannelMocksWithNoEnvOverride() throws IOException {
        List<PropertySource<?>> localYml = new YamlPropertySourceLoader()
                .load("application-local", new ClassPathResource("application-local.yml"));
        for (String key : List.of("app.client-channels.whatsapp.mock", "app.client-channels.slack.mock")) {
            Object raw = localYml.getFirst().getProperty(key);
            assertEquals("true", String.valueOf(raw), key + " phải là hằng true ở profile local");
        }
    }

    @Test
    void theImageDefaultsToTheProdProfile() throws IOException {
        List<String> env = Files.readAllLines(Path.of("Dockerfile")).stream()
                .map(String::trim)
                .filter(line -> line.startsWith("ENV SPRING_PROFILES_ACTIVE"))
                .toList();
        assertEquals(List.of("ENV SPRING_PROFILES_ACTIVE=prod"), env);
        assertTrue(Files.readString(Path.of("docker-compose.local.yml")).contains("SPRING_PROFILES_ACTIVE: local"),
                "compose local phải tự đặt profile, nếu không nó sẽ nhận `prod` từ image");
    }

    @Test
    void schedulingIsNeverSwitchedOffInProd() throws IOException {
        // N68: test tắt cron bằng app.scheduling.enabled=false; prod phải để trống (mặc định bật) hoặc true.
        // Kiểm cả application.yml vì prod nạp nó trước application-prod.yml.
        List<PropertySource<?>> baseYml = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        Binder baseBinder = new Binder(ConfigurationPropertySources.from(baseYml), new PropertySourcesPlaceholdersResolver(baseYml));
        assertTrue(baseBinder.bind("app.scheduling.enabled", Boolean.class).orElse(true), "application.yml tắt cron");
        assertTrue(prodBinder.bind("app.scheduling.enabled", Boolean.class).orElse(true), "application-prod.yml tắt cron");
    }
}
