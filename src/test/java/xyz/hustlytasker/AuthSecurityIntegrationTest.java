package xyz.hustlytasker;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.entity.PasswordResetOTP;
import xyz.hustlytasker.auth.entity.Session;
import xyz.hustlytasker.auth.repository.PasswordResetOTPRepository;
import xyz.hustlytasker.auth.repository.SessionRepository;
import xyz.hustlytasker.auth.service.AuthService;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
public class AuthSecurityIntegrationTest {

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

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtUtil jwtUtil;

    @Autowired
    private AuthService authService;

    @Autowired
    private PasswordResetOTPRepository passwordResetOTPRepository;

    @Autowired
    private SessionRepository sessionRepository;

    @Test
    void testJwtTampering_algNone() throws Exception {
        // Tạo JWT header với alg=none (bypass signature)
        // Header: {"alg":"none"} -> eyJhbGciOiJub25lIn0
        // Payload: {"sub":"test","exp":2000000000} -> eyJzdWIiOiJ0ZXN0IiwiZXhwIjoyMDAwMDAwMDAwfQ
        String tamperedToken = "eyJhbGciOiJub25lIn0.eyJzdWIiOiJ0ZXN0IiwiZXhwIjoyMDAwMDAwMDAwfQ.";

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tamperedToken);
        HttpEntity<String> entity = new HttpEntity<>(null, headers);

        // GET, không phải POST /api/auth/logout như trước — 2 lý do, phát hiện lúc vá F01-7:
        // (1) /api/auth/** permitAll ở tầng SecurityConfig (logout tự xử lý thiếu auth như
        // no-op, không phải endpoint nào cũng authenticated()), nên test cũ thật ra không đo
        // được "JWT giả có bị chặn không" — nó đo trúng CSRF (logout là POST và KHÔNG nằm
        // trong danh sách csrf.ignoringRequestMatchers, đúng chủ đích, xem PROJECT_STATE.md).
        // (2) CsrfFilter đứng TRƯỚC AnonymousAuthenticationFilter trong chain mặc định, nên lúc
        // CSRF từ chối, Authentication vẫn đang null (chưa kịp thành AnonymousAuthenticationToken)
        // — ExceptionTranslationFilter.isAnonymous(null) = false ⇒ đi nhầm qua AccessDeniedHandler
        // (403) thay vì AuthenticationEntryPoint (401). Endpoint GET bỏ qua CsrfFilter hoàn
        // toàn (chỉ áp cho POST/PUT/PATCH/DELETE), cô lập đúng luồng cần kiểm: JWT không hợp lệ
        // ⇒ AnonymousAuthenticationFilter set token ⇒ authenticated() từ chối ⇒ 401.
        String url = "http://localhost:" + port + "/api/v1/users/me";
        try {
            restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
            assert false;
        } catch (HttpClientErrorException e) {
            assert e.getStatusCode() == HttpStatus.UNAUTHORIZED : "Expected 401, got " + e.getStatusCode();
        }
    }

    // F01-4: context này boot KHÔNG có app.oauth2.google.client-id (mặc định rỗng), nên
    // oauth2Login không được gắn vào filter chain và /oauth2/** cũng không còn nằm trong danh
    // sách permitAll. Trước đây hai pattern đó permitAll vô điều kiện cho một endpoint không
    // tồn tại. Vế bật (có credential -> redirect sang Google) ở OAuth2LoginIntegrationTest.
    @Test
    void testOAuth2EndpointNotExposedWhenDisabled() {
        String url = "http://localhost:" + port + "/oauth2/authorization/google";
        try {
            ResponseEntity<String> response = restTemplate.getForEntity(url, String.class);
            assert false : "Expected the endpoint to be denied, got " + response.getStatusCode();
        } catch (HttpClientErrorException e) {
            // 401/403 (chặn bởi anyRequest().authenticated()) hoặc 404 — điều quan trọng là
            // KHÔNG có redirect sang accounts.google.com và không permitAll.
            assert e.getStatusCode() == HttpStatus.UNAUTHORIZED
                    || e.getStatusCode() == HttpStatus.FORBIDDEN
                    || e.getStatusCode() == HttpStatus.NOT_FOUND
                    : "Unexpected status " + e.getStatusCode();
        }
    }

    // F01-7: không có formLogin/httpBasic ⇒ trước đây Spring Security rơi về
    // Http403ForbiddenEntryPoint mặc định cho MỌI lỗi auth, kể cả "chưa có token" (đáng lẽ
    // phải là 401) — trả 403 rỗng, không đi qua GlobalExceptionHandler nên thiếu envelope
    // ApiResponse. RestAuthenticationEntryPoint (mới) phải trả đúng 401 + JSON envelope.
    @Test
    void testMissingTokenOnProtectedEndpointReturns401WithApiResponseEnvelope() {
        String url = "http://localhost:" + port + "/api/v1/users/me";
        try {
            restTemplate.getForEntity(url, String.class);
            assert false : "Expected 401 for a request with no token";
        } catch (HttpClientErrorException e) {
            assert e.getStatusCode() == HttpStatus.UNAUTHORIZED : "Expected 401, got " + e.getStatusCode();
            String body = e.getResponseBodyAsString();
            assert body.contains("\"code\":401") : "Response body missing ApiResponse envelope: " + body;
        }
    }

    // Sibling case của test trên: caller CÓ xác thực hợp lệ nhưng thiếu role — phải đi qua
    // RestAccessDeniedHandler (403 + envelope), không phải RestAuthenticationEntryPoint (401).
    // "/actuator/**" (trừ health/info) yêu cầu ROLE_ADMIN — dùng làm endpoint có sẵn để test,
    // không cần route nghiệp vụ riêng.
    @Test
    void testInsufficientRoleOnAdminOnlyEndpointReturns403WithApiResponseEnvelope() {
        User nonAdmin = userRepository.save(User.builder()
                .username("f017_nonadmin")
                .email("f017_nonadmin@example.com")
                .role(UserRole.USER)
                .sessionVersion(0)
                .emailVerified(true)
                .build());
        String accessToken = jwtUtil.generateAccessToken(nonAdmin.getId(), nonAdmin.getRole().name(), nonAdmin.getSessionVersion());

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);
        HttpEntity<String> entity = new HttpEntity<>(null, headers);

        String url = "http://localhost:" + port + "/actuator/beans";
        try {
            restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
            assert false : "Expected 403 for a non-admin hitting an ADMIN-only endpoint";
        } catch (HttpClientErrorException e) {
            assert e.getStatusCode() == HttpStatus.FORBIDDEN : "Expected 403, got " + e.getStatusCode();
            String body = e.getResponseBodyAsString();
            assert body.contains("\"code\":403") : "Response body missing ApiResponse envelope: " + body;
        }
    }

    @Test
    void testVerifyOtp_RaceCondition() throws InterruptedException {
        // Setup user
        User user = User.builder()
                .email("race@example.com")
                .username("raceuser")
                .password("Test1234!")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build();
        userRepository.save(user);

        // Setup OTP
        String rawOtp = "123456";
        String otpHash = jwtUtil.hashToken(rawOtp);
        PasswordResetOTP otp = PasswordResetOTP.builder()
                .userId(user.getId())
                .email("race@example.com")
                .otpHash(otpHash)
                .attemptCount(0)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();
        passwordResetOTPRepository.save(otp);

        int numberOfThreads = 10;
        ExecutorService executorService = Executors.newFixedThreadPool(numberOfThreads);
        CountDownLatch latch = new CountDownLatch(numberOfThreads);
        AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < numberOfThreads; i++) {
            executorService.execute(() -> {
                try {
                    HttpHeaders headers = new HttpHeaders();
                    headers.setContentType(MediaType.APPLICATION_JSON);
                    HttpEntity<String> entity = new HttpEntity<>("{\"email\":\"race@example.com\", \"otp\":\"123456\"}", headers);
                    String url = "http://localhost:" + port + "/api/auth/verify-otp";
                    ResponseEntity<String> response = restTemplate.postForEntity(url, entity, String.class);
                    if (response.getStatusCode() == HttpStatus.OK) {
                        successCount.incrementAndGet();
                    }
                } catch (Exception e) {
                    // ignore
                } finally {
                    latch.countDown();
                }
            });
        }
        latch.await();

        // Trong kịch bản pessimistic lock tốt (như có "FOR UPDATE"), hoặc trạng thái đã bị set consumed
        // Chỉ có 1 request được xử lý thành công trả về token, các request sau sẽ fail vì OTP không còn hợp lệ
        // Note: Do H2/PostgreSQL có thể xử lý transaction tốt, expectation là <= 10, nhưng tốt nhất là 1
        // (Thực tế với pessimistic lock, các thread sau sẽ bị block rồi fail vì attempt count update/consumed)
        assert successCount.get() == 1 || successCount.get() == 0; // 0 if all failed due to lock timeout, but 1 is ideal
    }

    // F01-12: verifyOtp() dùng @Transactional(noRollbackFor = AppException.class) chính xác vì
    // nhánh sai OTP phải PERSIST attemptCount/invalidatedAt rồi mới throw — không có nó, Spring
    // rollback toàn bộ transaction cùng exception và giới hạn 5 lần thử không bao giờ có hiệu
    // lực (đúng bug đã từng gặp ở login()/refresh(), xem F01-3). Một test Mockito thuần
    // (AuthServiceTest) chỉ chứng minh được code CÓ GỌI save() — nó bypass hẳn AOP proxy của
    // Spring nên không phát hiện được thiếu/sai noRollbackFor. Test này gọi qua HTTP thật (5
    // request riêng biệt, mỗi request là 1 transaction thật) rồi đọc lại DB để xác nhận việc
    // persist SỐNG SÓT qua transaction đã throw — đây mới là bài test co-rollback thật sự.
    @Test
    void testVerifyOtp_AttemptCountAndInvalidationSurviveTheThrownException() {
        User user = userRepository.save(User.builder()
                .email("otplockout@example.com")
                .username("otplockoutuser")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build());

        String correctOtp = "654321";
        PasswordResetOTP otp = passwordResetOTPRepository.save(PasswordResetOTP.builder()
                .userId(user.getId())
                .email("otplockout@example.com")
                .otpHash(jwtUtil.hashToken(correctOtp))
                .attemptCount(0)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build());

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String url = "http://localhost:" + port + "/api/auth/verify-otp";
        String wrongOtpBody = "{\"email\":\"otplockout@example.com\", \"otp\":\"000000\"}";

        for (int attempt = 1; attempt <= 4; attempt++) {
            HttpEntity<String> entity = new HttpEntity<>(wrongOtpBody, headers);
            try {
                restTemplate.postForEntity(url, entity, String.class);
                assert false : "Expected 400 INVALID_OTP for a wrong OTP";
            } catch (HttpClientErrorException e) {
                assert e.getStatusCode() == HttpStatus.BAD_REQUEST;
            }

            PasswordResetOTP reloaded = passwordResetOTPRepository.findById(otp.getId()).orElseThrow();
            assert reloaded.getAttemptCount() == attempt
                    : "Expected attemptCount=" + attempt + " to survive the thrown exception, got " + reloaded.getAttemptCount();
            assert reloaded.getInvalidatedAt() == null : "Should not invalidate before the 5th wrong attempt";
        }

        // Lần thứ 5: attemptCount chạm 5 -> invalidatedAt phải được set, cũng phải sống sót qua
        // exception. Từ đây trở đi OTP không còn valid (isValid() check attemptCount < 5), kể cả
        // gõ đúng OTP cũng bị từ chối vì findLatestActiveOtpForUpdate lọc invalidatedAt IS NULL.
        HttpEntity<String> fifthAttempt = new HttpEntity<>(wrongOtpBody, headers);
        try {
            restTemplate.postForEntity(url, fifthAttempt, String.class);
            assert false : "Expected 400 INVALID_OTP for the 5th wrong attempt";
        } catch (HttpClientErrorException e) {
            assert e.getStatusCode() == HttpStatus.BAD_REQUEST;
        }

        PasswordResetOTP afterFifth = passwordResetOTPRepository.findById(otp.getId()).orElseThrow();
        assert afterFifth.getAttemptCount() == 5;
        assert afterFifth.getInvalidatedAt() != null : "5th wrong attempt must invalidate the OTP, and it must persist";

        // Đúng OTP nhưng OTP đã bị invalidated -> vẫn bị từ chối, không "hồi sinh" được.
        HttpEntity<String> correctAfterLockout = new HttpEntity<>(
                "{\"email\":\"otplockout@example.com\", \"otp\":\"" + correctOtp + "\"}", headers);
        try {
            restTemplate.postForEntity(url, correctAfterLockout, String.class);
            assert false : "An invalidated OTP must not be verifiable even with the correct code";
        } catch (HttpClientErrorException e) {
            assert e.getStatusCode() == HttpStatus.BAD_REQUEST;
        }
    }

    /**
     * Trước bản vá này, test này tên hứa kiểm IDOR nhưng thân chỉ gọi {@code /logout} bằng
     * chính token của userA rồi assert 200 — userB được tạo ra nhưng không bao giờ dùng tới, và
     * comment ngay trong thân test tự thừa nhận "we don't have a specific IDOR endpoint exposed
     * in auth... just ensuring token auth is strictly parsed". Không endpoint nào trong module
     * auth nhận id người dùng khác qua path/param (mọi endpoint tự suy danh tính từ chính JWT của
     * caller), nên IDOR đúng nghĩa cổ điển không áp dụng được ở đây — nhưng có một thứ thật sự
     * đáng canh: {@code AuthServiceImpl.logout()} định danh session CẦN thu hồi thuần bằng hash
     * của refresh token trong body, không đối chiếu với {@code userId} của caller. Comment ngay
     * tại đó ghi lại một bug lịch sử đúng dạng này — logout ở máy A từng đá nhầm session của máy
     * B qua nhánh fallback theo userId (không có ORDER BY) — nên bài test đúng cho endpoint này
     * là: logout của userA (bằng đúng refresh token của userA) chỉ thu hồi session của userA,
     * tuyệt đối không đụng tới session của userB.
     */
    @Test
    void logout_onlyRevokesTheCallersOwnSession_leavesOtherUsersSessionUntouched() throws Exception {
        User userA = userRepository.save(User.builder().username("userA_" + UUID.randomUUID())
                .email("a_" + UUID.randomUUID() + "@a.com").role(UserRole.USER).build());
        User userB = userRepository.save(User.builder().username("userB_" + UUID.randomUUID())
                .email("b_" + UUID.randomUUID() + "@b.com").role(UserRole.USER).build());

        String rawRefreshTokenA = jwtUtil.generateRandomRefreshToken();
        String rawRefreshTokenB = jwtUtil.generateRandomRefreshToken();
        Session sessionA = sessionRepository.save(Session.builder()
                .userId(userA.getId()).refreshTokenHash(jwtUtil.hashToken(rawRefreshTokenA))
                .clientType(ClientType.MOBILE).expiresAt(LocalDateTime.now().plusDays(7)).build());
        Session sessionB = sessionRepository.save(Session.builder()
                .userId(userB.getId()).refreshTokenHash(jwtUtil.hashToken(rawRefreshTokenB))
                .clientType(ClientType.MOBILE).expiresAt(LocalDateTime.now().plusDays(7)).build());

        String accessTokenA = jwtUtil.generateAccessToken(userA.getId(), "USER", 0);
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(accessTokenA);
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<String> entity = new HttpEntity<>("{\"refreshToken\":\"" + rawRefreshTokenA + "\"}", headers);
        String url = "http://localhost:" + port + "/api/mobile/auth/logout";
        ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.POST, entity, String.class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        Session reloadedA = sessionRepository.findById(sessionA.getId()).orElseThrow();
        Session reloadedB = sessionRepository.findById(sessionB.getId()).orElseThrow();
        assertNotNull(reloadedA.getRevokedAt(), "session của chính userA phải bị thu hồi");
        assertNull(reloadedB.getRevokedAt(), "session của userB không được đụng tới khi userA logout");
    }
}
