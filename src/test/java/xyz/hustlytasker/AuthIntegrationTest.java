package xyz.hustlytasker;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
public class AuthIntegrationTest {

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
    }

    @LocalServerPort
    private int port;

    @MockitoBean
    private JavaMailSender javaMailSender;

    private RestTemplate restTemplate = new RestTemplate();

    @Test
    void contextLoads() {
        // Just verify context starts up successfully with DB + Redis
    }

    /**
     * Endpoint ném lỗi chỉ tồn tại trong test này. Endpoint tạm {@code /test-500} cũ trong WebAuthController đã bị gỡ
     * (a779d4e); từ đó test chỉ "xanh" nhờ route không tồn tại rơi xuống backstop 500. Khi GlobalExceptionHandler
     * trả 404 cho NoResourceFoundException thì test vỡ — nên test phải tự mang endpoint của mình.
     * Nằm dưới {@code /api/auth/**} (permitAll) để không cần token.
     */
    @TestConfiguration
    static class ThrowingEndpointConfig {
        @Bean
        ThrowingController throwingController() {
            return new ThrowingController();
        }
    }

    @RestController
    static class ThrowingController {
        @GetMapping("/api/auth/test-500")
        ResponseEntity<Void> test500() {
            throw new RuntimeException("Cố tình gây lỗi để test 500 Exception Handler");
        }
    }

    @Test
    void testGlobalExceptionHandler500() {
        String url = "http://localhost:" + port + "/api/auth/test-500";
        try {
            restTemplate.getForEntity(url, String.class);
            fail("Expected HttpServerErrorException");
        } catch (org.springframework.web.client.HttpServerErrorException ex) {
            assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ex.getStatusCode());
            String body = ex.getResponseBodyAsString();
            assertTrue(body.contains("\"traceId\":"));
            assertFalse(body.contains("Cố tình gây lỗi"));
            assertFalse(body.contains("Exception"));
        }
    }

    @Test
    void testUnknownRouteReturns404NotBackstop500() {
        String url = "http://localhost:" + port + "/api/auth/no-such-route";
        try {
            restTemplate.getForEntity(url, String.class);
            fail("Expected HttpClientErrorException.NotFound");
        } catch (HttpClientErrorException.NotFound ex) {
            String body = ex.getResponseBodyAsString();
            assertTrue(body.contains("\"code\":404"));
            assertFalse(body.contains("\"traceId\":"));
        }
    }

    @Test
    void testRateLimit_BlocksAfterLimit() throws Exception {
        String reqBody = "{\"emailOrUsername\":\"test@example.com\", \"password\":\"Password123!\"}";
        
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<String> entity = new HttpEntity<>(reqBody, headers);
        
        String url = "http://localhost:" + port + "/api/auth/login";
        for (int i = 0; i < 10; i++) {
            try {
                ResponseEntity<String> response = restTemplate.postForEntity(url, entity, String.class);
            } catch (HttpClientErrorException e) {
                assert e.getStatusCode() == HttpStatus.UNAUTHORIZED || e.getStatusCode() == HttpStatus.BAD_REQUEST || e.getStatusCode() == HttpStatus.FORBIDDEN || e.getStatusCode() == HttpStatus.NOT_FOUND;
            }
        }

        try {
            restTemplate.postForEntity(url, entity, String.class);
            assert false;
        } catch (HttpClientErrorException e) {
            assert e.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS;
        }
    }
}
