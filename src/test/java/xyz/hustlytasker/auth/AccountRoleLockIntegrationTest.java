package xyz.hustlytasker.auth;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.entity.Session;
import xyz.hustlytasker.auth.repository.LoginAttemptRepository;
import xyz.hustlytasker.auth.repository.SessionRepository;
import xyz.hustlytasker.auth.service.AuthService;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AF Giai đoạn E0 (AF-13, D-AF-20) — role {@code LOCKED} là khoá ở MỌI cửa phát/nhận token.
 *
 * <h2>Lỗ đang đo</h2>
 * Trước E0, chỉ {@code impersonate} đọc role {@code LOCKED}. {@code login}, {@code refresh},
 * {@code loginWithOAuth2} và {@code JwtAuthenticationFilter} (qua {@code CustomUserDetails.isAccountNonLocked})
 * chỉ đọc {@code lockedUntil} — khoá tạm do sai mật khẩu. Hệ cũ chặn role này ở cả lúc đăng nhập
 * ({@code auth-actions.ts:307}) lẫn mỗi request ({@code auth-guard.ts:40}), và script
 * {@code deactivate-legacy-client-accounts.ts} đã đổi mọi tài khoản CLIENT cũ sang LOCKED ⇒ sang Java các tài khoản
 * đó đăng nhập lại được.
 *
 * <h2>Vì sao tích hợp</h2>
 * Hai trong bốn cửa (filter, cookie refresh) chỉ tồn tại khi filter chain thật chạy — cùng lý lẽ
 * {@code ChangePasswordIntegrationTest} (C10). Đổi role bằng {@code userRepository.save} chứ không qua endpoint
 * khoá của E2: test này chỉ đo các CỬA, không đo lượt khoá — và nó phải đỏ/xanh độc lập với E2.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class AccountRoleLockIntegrationTest {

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

    private static final String PASSWORD = "OldPass@2026x";

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UserRepository userRepository;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private LoginAttemptRepository loginAttemptRepository;
    @Autowired private AuthService authService;

    private User newUser(String prefix, UserRole role) {
        return userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .password(passwordEncoder.encode(PASSWORD))
                .role(role)
                .emailVerified(true)
                .sessionVersion(0)
                .build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    /** Một phiên đang sống, không đi qua login (login có trần theo IP). Trả refresh token thô. */
    private String openSession(User user) {
        String raw = jwtUtil.generateRandomRefreshToken();
        sessionRepository.save(Session.builder()
                .userId(user.getId())
                .clientType(ClientType.WEB)
                .refreshTokenHash(jwtUtil.hashToken(raw))
                .ipAddress("10.0.0.9")
                .userAgent("other-device")
                .expiresAt(LocalDateTime.now().plusDays(7))
                .build());
        return raw;
    }

    private void setRole(User user, UserRole role) {
        User fresh = userRepository.findById(user.getId()).orElseThrow();
        fresh.setRole(role);
        userRepository.save(fresh);
    }

    /** MockMvc gọi từ loopback ⇒ {@code IpUtil} tin X-Forwarded-For; mỗi test một IP để trần login không nhiễu nhau. */
    private static String randomIp() {
        return "198.51.100." + ThreadLocalRandom.current().nextInt(1, 255);
    }

    private MvcResult login(String identifier, String password, String ip) throws Exception {
        return mockMvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailOrUsername\":\"" + identifier + "\",\"password\":\"" + password + "\"}"))
                .andReturn();
    }

    private boolean hasSession(String userId) {
        return sessionRepository.findAll().stream().anyMatch(s -> userId.equals(s.getUserId()));
    }

    // ───────────────────────────────────────────────── cửa 1 · đăng nhập mật khẩu

    /**
     * Mật khẩu ĐÚNG mà vẫn bị từ chối — và từ chối bằng đúng mã, đúng câu của "sai mật khẩu". Khác đi một chữ là
     * oracle "tài khoản này có thật và đang bị khoá", cùng lý lẽ nhánh {@code lockedUntil} ở {@code AuthServiceImpl.login}.
     */
    @Test
    void lockedRole_withTheCorrectPassword_isRefusedExactlyLikeAWrongPassword() throws Exception {
        String ip = randomIp();
        User control = newUser("e0_login_ctl", UserRole.USER);
        User locked = newUser("e0_login_locked", UserRole.LOCKED);

        MvcResult wrong = login(control.getEmail(), "Wrong@2026x", ip);
        assertEquals(401, wrong.getResponse().getStatus());

        MvcResult refused = login(locked.getEmail(), PASSWORD, ip);

        assertEquals(401, refused.getResponse().getStatus());
        assertNull(refused.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE));
        assertNull(refused.getResponse().getCookie(CookieUtil.REFRESH_TOKEN_COOKIE));
        jsonPath("$.code").value(ErrorCode.INVALID_CREDENTIALS.getCode()).match(refused);
        jsonPath("$.message").value(ErrorCode.INVALID_CREDENTIALS.getMessage()).match(refused);
        // Cùng mã, cùng câu với lượt sai mật khẩu của một tài khoản bình thường.
        jsonPath("$.message").value(ErrorCode.INVALID_CREDENTIALS.getMessage()).match(wrong);
        assertFalse(hasSession(locked.getId()), "không được tạo Session cho tài khoản LOCKED");
        // OC B7: query theo email đã xoá (N15, không caller main) — đọc thẳng bảng, cùng mệnh đề "đúng một dòng thất bại".
        assertEquals(1, loginAttemptRepository.findAll().stream()
                .filter(a -> locked.getEmail().equals(a.getEmailTried()) && !a.getSuccess()).count());
        // Khoá thủ công không phải đoán mật khẩu — không được đẩy tài khoản vào cửa sổ khoá tạm.
        assertEquals(0, userRepository.findById(locked.getId()).orElseThrow().getFailedLoginAttempts());
    }

    // ───────────────────────────────────────────────── cửa 2 · access token còn hạn

    @Test
    void anAccessTokenIssuedBeforeTheLock_isRejectedOnTheNextRequest() throws Exception {
        User user = newUser("e0_token", UserRole.USER);
        String token = bearerFor(user);

        // Đối chứng: token sống trước khi khoá, để 401 bên dưới không đến từ token hỏng sẵn.
        mockMvc.perform(get("/api/v1/users/me").header("Authorization", token)).andExpect(status().isOk());

        // Chỉ đổi role — KHÔNG bump sessionVersion — để test đo đúng vế role của filter, không đo vế sessionVersion.
        setRole(user, UserRole.LOCKED);

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", token)).andExpect(status().isUnauthorized());
    }

    // ───────────────────────────────────────────────── cửa 3 · refresh

    @Test
    void aRefreshTokenOfALockedAccount_isRefusedAndItsSessionRevoked() throws Exception {
        User user = newUser("e0_refresh", UserRole.USER);

        // Đối chứng: phiên này refresh được trước khi khoá.
        mockMvc.perform(post("/api/auth/refresh").with(csrf())
                        .cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, openSession(user))))
                .andExpect(status().isOk());

        String secondDevice = openSession(user);
        setRole(user, UserRole.LOCKED);

        mockMvc.perform(post("/api/auth/refresh").with(csrf())
                        .cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, secondDevice)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_TOKEN.getCode()));

        Session session = sessionRepository.findByRefreshTokenHash(jwtUtil.hashToken(secondDevice)).orElseThrow();
        assertNotNull(session.getRevokedAt(), "phiên của tài khoản LOCKED phải bị thu hồi, không chỉ bị từ chối một lần");
    }

    // ───────────────────────────────────────────────── cửa 4 · Google OAuth

    @Test
    void oauthLogin_ofAnOrdinaryAccount_stillIssuesASession() {
        // Đối chứng cho hai test dưới: nếu đường này cũng ném, hai test kia xanh vì lý do sai.
        User user = newUser("e0_oauth_ok", UserRole.USER);

        assertNotNull(authService.loginWithOAuth2(user.getId(), ClientType.WEB, "10.0.0.1", "ua").getAccessToken());
        assertTrue(hasSession(user.getId()));
    }

    @Test
    void oauthLogin_ofALockedRole_isRefusedWithoutCreatingASession() {
        User locked = newUser("e0_oauth_locked", UserRole.LOCKED);

        AppException ex = assertThrows(AppException.class,
                () -> authService.loginWithOAuth2(locked.getId(), ClientType.WEB, "10.0.0.1", "ua"));

        assertEquals(ErrorCode.INVALID_CREDENTIALS, ex.getErrorCode());
        assertFalse(hasSession(locked.getId()));
    }

    /** Một vị ngữ cho mọi cửa (D-AF-20): khoá tạm cũng chặn OAuth, như filter vốn đã chặn token của nó. */
    @Test
    void oauthLogin_insideTheTemporaryLockoutWindow_isRefusedByTheSamePredicate() {
        User user = newUser("e0_oauth_window", UserRole.USER);
        user.setLockedUntil(LocalDateTime.now().plusMinutes(10));
        userRepository.save(user);

        AppException ex = assertThrows(AppException.class,
                () -> authService.loginWithOAuth2(user.getId(), ClientType.WEB, "10.0.0.1", "ua"));

        assertEquals(ErrorCode.INVALID_CREDENTIALS, ex.getErrorCode());
        assertFalse(hasSession(user.getId()));
    }

    // ───────────────────────────────────────────────── OC B6 (OPEN_ITEMS N57, Q-OC-6 = b) · role CLIENT toàn cục

    /*
     * Java không bao giờ tạo User role CLIENT (đăng ký/Google ⇒ USER); hàng CLIENT là tồn dư hệ cũ, nơi cổng khách theo tài
     * khoản đã bị gỡ (khách vào bằng link /share) và middleware đẩy mọi phiên CLIENT về /login. Trước bản vá Java để CLIENT
     * đăng nhập, refresh và OAuth như nhân viên. Nay User.isLockedAt coi CLIENT như LOCKED ở mọi cửa.
     */

    @Test
    void clientRole_withTheCorrectPassword_isRefusedExactlyLikeAWrongPassword() throws Exception {
        User client = newUser("b6_login_client", UserRole.CLIENT);

        MvcResult refused = login(client.getEmail(), PASSWORD, randomIp());

        assertEquals(401, refused.getResponse().getStatus());
        assertNull(refused.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE));
        jsonPath("$.code").value(ErrorCode.INVALID_CREDENTIALS.getCode()).match(refused);
        jsonPath("$.message").value(ErrorCode.INVALID_CREDENTIALS.getMessage()).match(refused);
        assertFalse(hasSession(client.getId()));
        assertEquals(0, userRepository.findById(client.getId()).orElseThrow().getFailedLoginAttempts());
    }

    @Test
    void anAccessTokenOfAClientRoleAccount_isRejected() throws Exception {
        User client = newUser("b6_token_client", UserRole.CLIENT);

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", bearerFor(client))).andExpect(status().isUnauthorized());
    }

    @Test
    void aRefreshTokenOfAClientRoleAccount_isRefusedAndItsSessionRevoked() throws Exception {
        User client = newUser("b6_refresh_client", UserRole.CLIENT);
        String raw = openSession(client);

        mockMvc.perform(post("/api/auth/refresh").with(csrf()).cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, raw)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_TOKEN.getCode()));
        assertNotNull(sessionRepository.findByRefreshTokenHash(jwtUtil.hashToken(raw)).orElseThrow().getRevokedAt());
    }

    @Test
    void oauthLogin_ofAClientRoleAccount_isRefusedWithoutCreatingASession() {
        User client = newUser("b6_oauth_client", UserRole.CLIENT);

        AppException ex = assertThrows(AppException.class,
                () -> authService.loginWithOAuth2(client.getId(), ClientType.WEB, "10.0.0.1", "ua"));

        assertEquals(ErrorCode.INVALID_CREDENTIALS, ex.getErrorCode());
        assertFalse(hasSession(client.getId()));
    }
}
