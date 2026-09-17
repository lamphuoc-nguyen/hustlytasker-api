package xyz.hustlytasker.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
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
import xyz.hustlytasker.auth.entity.LoginAttempt;
import xyz.hustlytasker.auth.repository.LoginAttemptRepository;
import xyz.hustlytasker.auth.repository.SessionRepository;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OC B7 (OPEN_ITEMS N15, Q-OC-7 = c, 2026-09-17) — khoá đăng nhập theo cửa sổ trượt 15 phút đọc từ {@code LoginAttempt}.
 *
 * <h2>Lỗ đang đo</h2>
 * Trước B7 khoá dựa trên bộ đếm {@code User.failedLoginAttempts} không bao giờ tự hết hạn: 5 lần gõ nhầm rải rác cả tháng
 * vẫn khoá, và <b>một IP bất kỳ</b> biết email/username gửi 5 mật khẩu sai mỗi 15 phút là giữ tài khoản đó khoá mãi. Vì
 * {@code lockedUntil} nằm trong {@code User.isLockedAt}, khoá đó còn đá luôn phiên đang sống của chủ tài khoản (filter 401,
 * refresh thu hồi phiên). Hai query đọc của {@code LoginAttemptRepository} có từ F01 nhưng chưa ai gọi.
 *
 * <h2>Luật sau B7</h2>
 * <ul>
 *   <li>5 lần sai mật khẩu từ cùng (tài khoản, IP) trong 15 phút ⇒ IP đó không đăng nhập được tài khoản đó, kể cả mật khẩu
 *       đúng; IP khác và phiên đang sống không bị ảnh hưởng.</li>
 *   <li>20 lần sai từ mọi IP trong 15 phút ⇒ {@code lockedUntil} 15 phút như khoá cũ (mọi cửa).</li>
 *   <li>Lượt bị chặn/khoá không được đếm tiếp; đăng nhập thành công hoặc đặt lại mật khẩu mở cửa sổ mới.</li>
 * </ul>
 * Tích hợp vì cửa sổ là câu JPQL trên Postgres thật, và "phiên đang sống" chỉ đo được qua filter chain thật.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class LoginLockoutWindowIntegrationTest {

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
    private static final String WRONG = "Wrong@2026x";
    private static final AtomicInteger IP_SEQ = new AtomicInteger(1);

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UserRepository userRepository;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private LoginAttemptRepository loginAttemptRepository;
    @Autowired private StringRedisTemplate redisTemplate;

    private User newUser(String prefix) {
        return userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .password(passwordEncoder.encode(PASSWORD))
                .role(UserRole.USER)
                .emailVerified(true)
                .sessionVersion(0)
                .build());
    }

    /** Mỗi lời gọi một IP chưa ai dùng trong class — trần Redis 10/phút theo IP không được nhiễu giữa các test. */
    private static String freshIp() {
        int n = IP_SEQ.getAndIncrement();
        return "203.0." + (n / 250) + "." + (n % 250 + 1);
    }

    private MvcResult login(String identifier, String password, String ip) throws Exception {
        return mockMvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailOrUsername\":\"" + identifier + "\",\"password\":\"" + password + "\"}"))
                .andReturn();
    }

    private void wrongTimes(User user, String ip, int times) throws Exception {
        for (int i = 0; i < times; i++) {
            assertEquals(401, login(user.getEmail(), WRONG, ip).getResponse().getStatus());
        }
    }

    private boolean hasSession(String userId) {
        return sessionRepository.findAll().stream().anyMatch(s -> userId.equals(s.getUserId()));
    }

    private User reload(User user) {
        return userRepository.findById(user.getId()).orElseThrow();
    }

    // ───────────────────────────────────────────────── (tài khoản, IP)

    /** Ghim của checklist B7: sai 5 lần ⇒ lần 6 ĐÚNG mật khẩu từ cùng IP vẫn bị từ chối, cùng mã và câu với sai mật khẩu. */
    @Test
    void fiveWrongPasswordsFromOneIp_thenTheCorrectPasswordFromThatIp_isStillRefused() throws Exception {
        User user = newUser("b7_same_ip");
        String ip = freshIp();

        wrongTimes(user, ip, 5);
        MvcResult refused = login(user.getEmail(), PASSWORD, ip);

        assertEquals(401, refused.getResponse().getStatus());
        jsonPath("$.code").value(ErrorCode.INVALID_CREDENTIALS.getCode()).match(refused);
        jsonPath("$.message").value(ErrorCode.INVALID_CREDENTIALS.getMessage()).match(refused);
        assertNull(refused.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE));
        assertFalse(hasSession(user.getId()));
    }

    @Test
    void fourWrongPasswordsFromOneIp_thenTheCorrectPassword_logsIn() throws Exception {
        // Đối chứng biên: trần là 5, không phải 4.
        User user = newUser("b7_four");
        String ip = freshIp();

        wrongTimes(user, ip, 4);

        assertEquals(200, login(user.getEmail(), PASSWORD, ip).getResponse().getStatus());
    }

    /** Lỗ chính của B7: một người lạ từ một IP không còn khoá được chủ tài khoản đang ở IP khác. */
    @Test
    void fiveWrongPasswordsFromOneIp_doNotLockOutTheOwnerOnAnotherIp() throws Exception {
        User user = newUser("b7_other_ip");

        wrongTimes(user, freshIp(), 5);

        assertEquals(200, login(user.getEmail(), PASSWORD, freshIp()).getResponse().getStatus());
        assertNull(reload(user).getLockedUntil());
    }

    @Test
    void fiveWrongPasswordsFromOneIp_doNotEndTheOwnersLiveSession() throws Exception {
        User user = newUser("b7_live");
        String token = "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
        mockMvc.perform(get("/api/v1/users/me").header("Authorization", token)).andExpect(status().isOk());

        wrongTimes(user, freshIp(), 5);

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", token)).andExpect(status().isOk());
    }

    /**
     * Lượt bị chặn không được đếm vào trần chung của tài khoản — nếu đếm, một IP chỉ cần kiên nhẫn (trần Redis 10/phút) dồn
     * đủ 19 dòng, rồi MỘT lượt sai từ IP thứ hai là chạm 20 và khoá cả tài khoản, đúng cái lỗ vừa bịt. Lượt từ IP thứ hai là
     * bắt buộc: nhánh bị chặn không tự chạy câu đếm trần chung, nên chỉ một IP thì bản đếm nhầm vẫn xanh (phá thử M2).
     * Xoá key Redis giữa các loạt để giả lập thời gian trôi.
     */
    @Test
    void attemptsRefusedByTheIpBlock_doNotCountTowardsTheAccountLock() throws Exception {
        User user = newUser("b7_blocked_not_counted");
        String ip = freshIp();

        for (int round = 0; round < 3; round++) {
            wrongTimes(user, ip, 8);
            redisTemplate.delete("ratelimit:login:" + ip);
        }
        wrongTimes(user, freshIp(), 1);

        assertEquals(200, login(user.getEmail(), PASSWORD, freshIp()).getResponse().getStatus());
        assertNull(reload(user).getLockedUntil());
    }

    // ───────────────────────────────────────────────── trần chung của tài khoản

    @Test
    void nineteenWrongPasswordsAcrossIps_doNotLockTheAccount() throws Exception {
        User user = newUser("b7_nineteen");
        for (int i = 0; i < 4; i++) {
            wrongTimes(user, freshIp(), 4);
        }
        wrongTimes(user, freshIp(), 3);

        assertEquals(200, login(user.getEmail(), PASSWORD, freshIp()).getResponse().getStatus());
    }

    @Test
    void twentyWrongPasswordsAcrossFourIps_lockTheAccountEverywhere() throws Exception {
        User user = newUser("b7_twenty");
        for (int i = 0; i < 4; i++) {
            wrongTimes(user, freshIp(), 5);
        }

        MvcResult refused = login(user.getEmail(), PASSWORD, freshIp());

        assertEquals(401, refused.getResponse().getStatus());
        jsonPath("$.code").value(ErrorCode.INVALID_CREDENTIALS.getCode()).match(refused);
        assertNotNull(reload(user).getLockedUntil());
        assertTrue(reload(user).getLockedUntil().isAfter(LocalDateTime.now().plusMinutes(14)));
        assertFalse(hasSession(user.getId()));
    }

    // ───────────────────────────────────────────────── cửa sổ trượt

    /**
     * Gõ nhầm từ lâu không còn tính. Dựng đúng trạng thái một tài khoản thật trước B7: bốn lần sai cũ nằm trong bảng VÀ trong
     * bộ đếm vĩnh viễn. Trước B7 thêm một lần sai là khoá; sau B7 chỉ một lần sai nằm trong cửa sổ.
     */
    @Test
    void failuresOlderThanFifteenMinutes_doNotCount() throws Exception {
        User user = newUser("b7_old");
        String ip = freshIp();
        for (int i = 0; i < 4; i++) {
            loginAttemptRepository.save(LoginAttempt.builder()
                    .userId(user.getId())
                    .emailTried(user.getEmail())
                    .ipAddress(ip)
                    .success(false)
                    .failReason("Invalid credentials")
                    .createdAt(LocalDateTime.now().minusMinutes(16 + i))
                    .build());
        }
        User stale = reload(user);
        stale.setFailedLoginAttempts(4);
        userRepository.save(stale);

        wrongTimes(user, ip, 1);

        assertEquals(200, login(user.getEmail(), PASSWORD, ip).getResponse().getStatus());
    }

    @Test
    void aSuccessfulLogin_startsAFreshWindow() throws Exception {
        User user = newUser("b7_reset");
        String ip = freshIp();

        wrongTimes(user, ip, 4);
        assertEquals(200, login(user.getEmail(), PASSWORD, ip).getResponse().getStatus());
        wrongTimes(user, ip, 4);

        assertEquals(200, login(user.getEmail(), PASSWORD, ip).getResponse().getStatus());
    }
}
