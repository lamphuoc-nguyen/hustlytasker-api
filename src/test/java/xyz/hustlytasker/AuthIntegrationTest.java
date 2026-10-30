package xyz.hustlytasker;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.HttpClientErrorException;
import xyz.hustlytasker.support.AbstractIntegrationTest;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class AuthIntegrationTest extends AbstractIntegrationTest {

    @LocalServerPort
    private int port;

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

        /**
         * N75: chỉ nhận POST JSON — để thử sai method (405) và sai Content-Type (415). Đặt dưới {@code /api/v1/webhooks/**}
         * vì đó là đường vừa public vừa miễn CSRF (POST dưới /api/auth/** chỉ miễn CSRF cho đúng login/signup/... ⇒ 403).
         */
        @PostMapping(value = "/api/v1/webhooks/test-post-json", consumes = MediaType.APPLICATION_JSON_VALUE)
        ResponseEntity<Void> postJson(@RequestBody java.util.Map<String, Object> body) {
            return ResponseEntity.noContent().build();
        }

        /** N75: tham số query bắt buộc — để thử thiếu tham số (400). */
        @GetMapping("/api/auth/test-required-param")
        ResponseEntity<Void> requiredParam(@RequestParam String q) {
            return ResponseEntity.noContent().build();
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

    /**
     * N75: sai HTTP method từng rơi xuống backstop ⇒ 500 kèm traceId + một dòng ERROR đầy stacktrace (đo được ở
     * {@code GET /api/v1/webhooks/paddle} trên site live). Lỗi của client: 405, header {@code Allow}, không traceId.
     */
    @Test
    void testWrongMethodReturns405NotBackstop500() {
        String url = "http://localhost:" + port + "/api/v1/webhooks/test-post-json";
        try {
            restTemplate.getForEntity(url, String.class);
            fail("Expected HttpClientErrorException.MethodNotAllowed");
        } catch (HttpClientErrorException.MethodNotAllowed ex) {
            String body = ex.getResponseBodyAsString();
            assertTrue(body.contains("\"code\":405"), body);
            assertFalse(body.contains("\"traceId\":"), body);
            assertNotNull(ex.getResponseHeaders());
            assertTrue(ex.getResponseHeaders().getAllow().contains(HttpMethod.POST), "Allow phải nêu POST");
        }
    }

    /** N75 (cùng lỗ): sai Content-Type cho endpoint nhận JSON ⇒ 415, không phải 500. */
    @Test
    void testWrongContentTypeReturns415NotBackstop500() {
        String url = "http://localhost:" + port + "/api/v1/webhooks/test-post-json";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.TEXT_PLAIN);
        try {
            restTemplate.postForEntity(url, new HttpEntity<>("hello", headers), String.class);
            fail("Expected HttpClientErrorException.UnsupportedMediaType");
        } catch (HttpClientErrorException.UnsupportedMediaType ex) {
            String body = ex.getResponseBodyAsString();
            assertTrue(body.contains("\"code\":415"), body);
            assertFalse(body.contains("\"traceId\":"), body);
        }
    }

    /** N75 (cùng lỗ): thiếu tham số query bắt buộc ⇒ 400 nêu TÊN tham số, không phải 500. */
    @Test
    void testMissingRequiredParamReturns400NotBackstop500() {
        String url = "http://localhost:" + port + "/api/auth/test-required-param";
        try {
            restTemplate.getForEntity(url, String.class);
            fail("Expected HttpClientErrorException.BadRequest");
        } catch (HttpClientErrorException.BadRequest ex) {
            String body = ex.getResponseBodyAsString();
            assertTrue(body.contains("\"code\":400"), body);
            assertTrue(body.contains("'q'"), body);
            assertFalse(body.contains("\"traceId\":"), body);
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
