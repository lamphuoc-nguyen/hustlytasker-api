package xyz.hustlytasker.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F01-4: oauth2Login đã được wire vào filter chain hay chưa.
 *
 * <p>Trước đây `SecurityConfig` permitAll `/oauth2/**` nhưng không có `.oauth2Login(...)`, nên
 * `/oauth2/authorization/google` **không tồn tại** — hai bean OAuth2 là code chết. Không test
 * nào chạm tới endpoint đó nên tình trạng này sống sót qua cả một vòng review. Test này chạy
 * với credential giả và đi qua đúng filter chain thật.
 *
 * <p>Trường hợp ngược lại (không có credential → endpoint không được mở) nằm ở
 * {@code AuthSecurityIntegrationTest.testOAuth2EndpointNotExposedWhenDisabled}, vì nó cần một
 * ApplicationContext không có property này.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
public class OAuth2LoginIntegrationTest {

    @Container
    public static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    public static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        // Credential giả: đủ để dựng ClientRegistration và sinh URL redirect, không gọi ra ngoài.
        registry.add("app.oauth2.google.client-id", () -> "test-client-id");
        registry.add("app.oauth2.google.client-secret", () -> "test-client-secret");
    }

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ClientRegistrationRepository clientRegistrationRepository;

    @Test
    void authorizationEndpoint_redirectsToGoogle_whenCredentialsConfigured() throws Exception {
        var result = mockMvc.perform(get("/oauth2/authorization/google"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().exists("Location"))
                .andReturn();

        String location = result.getResponse().getHeader("Location");
        assertThat(location).startsWith("https://accounts.google.com/o/oauth2/v2/auth");
        assertThat(location).contains("client_id=test-client-id");
        assertThat(location).contains("response_type=code");
        // Callback phải rơi vào đúng pattern đang được permitAll: /login/oauth2/**
        assertThat(location).contains("redirect_uri=http://localhost/login/oauth2/code/google");
    }

    @Test
    void callbackEndpoint_isMapped_andRejectsRequestWithoutAuthorizationRequest() throws Exception {
        // Không có authorization request nào trong session -> OAuth2LoginAuthenticationFilter
        // fail và đi qua failure handler của ta (redirect về frontend kèm ?error=oauth2),
        // KHÔNG phải 404 (nghĩa là endpoint có thật) và không phải /login?error mặc định.
        var result = mockMvc.perform(get("/login/oauth2/code/google").param("code", "dummy").param("state", "dummy"))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        assertThat(result.getResponse().getHeader("Location")).contains("error=oauth2");
    }

    @Test
    void googleRegistration_doesNotRequestOpenidScope() throws Exception {
        // Pin quyết định ở GoogleOAuth2ClientConfig: thêm "openid" sẽ đẩy luồng sang nhánh OIDC,
        // khiến CustomOAuth2UserService (cùng guard chống pre-hijacking bên trong) không bao giờ
        // được gọi và success handler ClassCastException khi cast sang CustomOAuth2User.
        ClientRegistration google = clientRegistrationRepository.findByRegistrationId("google");

        assertThat(google).isNotNull();
        assertThat(google.getScopes()).containsExactlyInAnyOrder("profile", "email");
        assertThat(google.getScopes()).doesNotContain("openid");
    }
}
