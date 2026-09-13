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

    @Test
    void mediaFallsBackToRealStorageWhenMediaMockIsMissing() {
        assertFalse(bindBoolean("app.media.mock"));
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
}
