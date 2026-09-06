package xyz.hustlytasker.auth;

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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.entity.Session;
import xyz.hustlytasker.auth.repository.SessionRepository;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import jakarta.servlet.http.Cookie;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P8 Giai đoạn C — {@code POST /api/v1/users/me/password}.
 *
 * <h2>Vì sao mọi test ở đây là tích hợp, không Mockito (C10)</h2>
 * Điều quan trọng nhất giai đoạn này phải chứng minh — <i>access token cũ chết ngay lượt sau</i> —
 * <b>không thể</b> chứng minh bằng Mockito: nó xảy ra trong {@code JwtAuthenticationFilter}, tức
 * trước khi bất kỳ service nào được gọi. Một unit test gọi thẳng
 * {@code authService.changePassword(...)} sẽ xanh y hệt dù {@code sessionVersion} có được bump hay
 * không, vì không có filter nào chạy. Đây đúng là bài học {@code F01-12} đã trả giá một lần.
 *
 * <p>Cùng lý do, test "thiết bị khác bị đá" đi qua {@code POST /api/auth/refresh} thật với một
 * cookie refresh thật, chứ không assert trên {@code sessionRepository}: cái cần chứng minh là
 * <b>người dùng đó không quay lại được</b>, không phải là một cột trong bảng đã đổi giá trị.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ChangePasswordIntegrationTest {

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

    private static final String CURRENT_PASSWORD = "OldPass@2026x";
    private static final String NEW_PASSWORD = "BrandNew@2026x";

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UserRepository userRepository;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private AuditLogRepository auditLogRepository;

    /** User có mật khẩu thật, dùng cho mọi test trừ nhánh tài khoản Google. */
    private User newUserWithPassword(String prefix) {
        return userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .password(passwordEncoder.encode(CURRENT_PASSWORD))
                .role(UserRole.USER)
                // `emailVerified` phải là true: login chặn email chưa xác thực bằng
                // EMAIL_NOT_VERIFIED (403). Không liên quan tới changePassword, nhưng test
                // "đổi xong đăng nhập lại được" cần một user đăng nhập được ngay từ đầu.
                .emailVerified(true)
                .sessionVersion(0)
                .build());
    }

    /** Tài khoản chỉ đăng nhập bằng Google: cột `password` là NULL. */
    private User newGoogleUser(String prefix) {
        return userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER)
                .authProvider("google")
                .googleId("g_" + UUID.randomUUID())
                .sessionVersion(0)
                .build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private String body(String current, String next) {
        return "{\"currentPassword\":\"" + current + "\",\"newPassword\":\"" + next + "\"}";
    }

    /**
     * Dựng một phiên đang sống của THIẾT BỊ KHÁC, không đi qua login (login có trần theo IP và sẽ
     * làm nhiễu test khác trong cùng class). Trả về refresh token thô để nạp vào cookie.
     */
    private String openSessionOnAnotherDevice(User user) {
        String rawRefreshToken = jwtUtil.generateRandomRefreshToken();
        sessionRepository.save(Session.builder()
                .userId(user.getId())
                .clientType(ClientType.WEB)
                .refreshTokenHash(jwtUtil.hashToken(rawRefreshToken))
                .ipAddress("10.0.0.9")
                .userAgent("other-device")
                .expiresAt(LocalDateTime.now().plusDays(7))
                .build());
        return rawRefreshToken;
    }

    // ───────────────────────────────────────────────── C10 · điều quan trọng nhất

    /**
     * C10 — hai lượt request THẬT. Lượt một đổi mật khẩu và phải thành công; lượt hai dùng lại đúng
     * access token đó và phải 401. Nếu {@code sessionVersion} không được bump, hoặc bump mà filter
     * không kiểm, lượt hai sẽ trả 200 và test đỏ.
     */
    @Test
    void changePassword_invalidatesTheVeryTokenThatCalledIt_onTheNextRequest() throws Exception {
        User user = newUserWithPassword("c10");
        String oldToken = bearerFor(user);

        // Token còn sống TRƯỚC khi đổi — ca đối chứng, để một kết quả 401 ở dưới không đến từ việc
        // token vốn đã hỏng sẵn vì lý do khác.
        mockMvc.perform(get("/api/v1/users/me").header("Authorization", oldToken))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", oldToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CURRENT_PASSWORD, NEW_PASSWORD)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", oldToken))
                .andExpect(status().isUnauthorized());
    }

    /** msg#24 — người vừa đổi mật khẩu KHÔNG bị đá ra: cookie mới đi kèm ngay trong response. */
    @Test
    void changePassword_reissuesCookies_soTheCallerStaysLoggedIn() throws Exception {
        User user = newUserWithPassword("c5_reissue");

        var result = mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CURRENT_PASSWORD, NEW_PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(cookie().exists(CookieUtil.ACCESS_TOKEN_COOKIE))
                .andExpect(cookie().exists(CookieUtil.REFRESH_TOKEN_COOKIE))
                .andReturn();

        // Và cookie đó phải THẬT SỰ dùng được ở request kế tiếp — cookie tồn tại không đồng nghĩa
        // cookie hợp lệ (nó có thể mang sessionVersion cũ, đúng lỗi mà thứ tự các bước dễ gây ra).
        String newAccess = result.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE).getValue();
        mockMvc.perform(get("/api/v1/users/me").cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, newAccess)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(user.getId()));
    }

    /**
     * C5 — ghim THỨ TỰ của hai bước, thứ mà test "cookie mới dùng được" ngay trên KHÔNG bắt được.
     *
     * <p>Access token là JWT: nó hợp lệ hay không chỉ phụ thuộc chữ ký + {@code sessionVersion},
     * <b>không</b> phụ thuộc hàng {@code Session}. Nên nếu {@code revokeAllByUserId} bị đặt SAU
     * {@code createSessionAndGenerateTokens}, nó sẽ thu hồi luôn phiên vừa tạo cho chính người gọi —
     * mà access token của họ vẫn chạy bình thường tới 15 phút, và mọi test dùng access token vẫn
     * xanh. Cái chết chỉ lộ ra khi họ đi làm mới phiên: {@code /refresh} sẽ từ chối, và người vừa đổi
     * mật khẩu bị đăng xuất vào một thời điểm ngẫu nhiên sau đó, không ai nối được với nguyên nhân.
     *
     * <p>Test này đi đúng đường đó: lấy refresh cookie MỚI từ chính response của lượt đổi mật khẩu,
     * rồi dùng nó để {@code /refresh} thật.
     */
    @Test
    void changePassword_leavesTheCallersOwnRefreshTokenUsable_pinningRevokeBeforeCreateOrder() throws Exception {
        User user = newUserWithPassword("c5_order");

        var result = mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CURRENT_PASSWORD, NEW_PASSWORD)))
                .andExpect(status().isOk())
                .andReturn();

        String newRefresh = result.getResponse().getCookie(CookieUtil.REFRESH_TOKEN_COOKIE).getValue();

        mockMvc.perform(post("/api/auth/refresh")
                        .with(csrf())
                        .cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, newRefresh)))
                .andExpect(status().isOk());
    }

    /**
     * C5 — thiết bị KHÁC bị đá thật. Đây là test bảo vệ quyết định "phải thu hồi session, không chỉ
     * bump sessionVersion": nếu bỏ dòng {@code revokeAllByUserId}, thiết bị kia vẫn
     * {@code /refresh} thành công và nhận access token mới hợp lệ — lời hứa "đổi mật khẩu đá mọi
     * thiết bị" sai một cách im lặng.
     */
    @Test
    void changePassword_revokesOtherDevices_soTheirRefreshTokenNoLongerWorks() throws Exception {
        User user = newUserWithPassword("c5_other");
        String otherDeviceRefresh = openSessionOnAnotherDevice(user);

        // Ca đối chứng: trước khi đổi, thiết bị kia refresh được bình thường.
        mockMvc.perform(post("/api/auth/refresh")
                        .with(csrf())
                        .cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, otherDeviceRefresh)))
                .andExpect(status().isOk());

        // Lượt refresh trên đã xoay token, nên mở một phiên mới để đo đúng thứ cần đo.
        String secondDeviceRefresh = openSessionOnAnotherDevice(user);

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CURRENT_PASSWORD, NEW_PASSWORD)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/refresh")
                        .with(csrf())
                        .cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, secondDeviceRefresh)))
                .andExpect(status().is4xxClientError());
    }

    // ───────────────────────────────────────────────── C2 · tài khoản Google

    /**
     * C2 / D9 — thông điệp phải NGUYÊN VĂN hệ cũ ({@code profile-actions.ts:567}). Đây là chữ người
     * dùng đọc, và nó phải CHỈ ĐƯỜNG: không ai tự đoán được rằng "Quên mật khẩu" là cách đặt mật
     * khẩu lần đầu cho một tài khoản OAuth.
     */
    @Test
    void changePassword_onGoogleAccountWithNoPassword_isRejectedWithTheVerbatimLegacyMessage() throws Exception {
        User user = newGoogleUser("c2_google");

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("bat-ky-gi", NEW_PASSWORD)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1232))
                .andExpect(jsonPath("$.message")
                        .value("Tài khoản này đăng nhập bằng Google. Dùng \"Quên mật khẩu\" để đặt mật khẩu lần đầu."));

        assertNull(userRepository.findById(user.getId()).orElseThrow().getPassword(),
                "nhanh nay khong duoc dat mat khau moi");
    }

    // ───────────────────────────────────────────────── C3 · sai mật khẩu hiện tại

    @Test
    void changePassword_withWrongCurrentPassword_isRejectedAndChangesNothing() throws Exception {
        User user = newUserWithPassword("c3_wrong");
        String hashBefore = user.getPassword();

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("SaiHoanToan@2026x", NEW_PASSWORD)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1231))
                .andExpect(jsonPath("$.message").value("Mật khẩu hiện tại không đúng"));

        User after = userRepository.findById(user.getId()).orElseThrow();
        assertEquals(hashBefore, after.getPassword(), "mat khau khong duoc doi");
        assertEquals(0, after.getSessionVersion(),
                "luot that bai KHONG duoc bump sessionVersion — neu khong, doan sai mat khau se da chinh chu ra");
    }

    // ───────────────────────────────────────────────── C4 · chính sách mật khẩu

    @Test
    void changePassword_withWeakNewPassword_isRejectedByTheExistingPolicyValidator() throws Exception {
        User user = newUserWithPassword("c4_weak");

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CURRENT_PASSWORD, "yeuqua")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1008));

        assertEquals(0, userRepository.findById(user.getId()).orElseThrow().getSessionVersion());
    }

    /** Guard đã có của {@code resetPassword}, nay chạy được chắc chắn vì nhánh null đã bị chặn trên. */
    @Test
    void changePassword_toTheSamePasswordAlreadyInUse_isRejected() throws Exception {
        User user = newUserWithPassword("c4_same");

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CURRENT_PASSWORD, CURRENT_PASSWORD)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1010));
    }

    // ───────────────────────────────────────────────── C6 · dấu vết trong dữ liệu

    @Test
    void changePassword_setsLastPasswordChangedAt_andActuallyStoresTheNewHash() throws Exception {
        User user = newUserWithPassword("c6");
        String hashBefore = user.getPassword();
        assertNull(user.getLastPasswordChangedAt());

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CURRENT_PASSWORD, NEW_PASSWORD)))
                .andExpect(status().isOk());

        User after = userRepository.findById(user.getId()).orElseThrow();
        assertNotNull(after.getLastPasswordChangedAt(), "C6 — dau vet con lai trong du lieu");
        assertNotEquals(hashBefore, after.getPassword());
        assertTrue(passwordEncoder.matches(NEW_PASSWORD, after.getPassword()),
                "mat khau moi phai dung la cai vua gui len");
        assertEquals(1, after.getSessionVersion());
    }

    // ───────────────────────────────────────────────── C9 · audit

    @Test
    void changePassword_writesOneAuditRow_withBothTenantAxesNull() throws Exception {
        User user = newUserWithPassword("c9_audit");

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CURRENT_PASSWORD, NEW_PASSWORD)))
                .andExpect(status().isOk());

        List<AuditLog> rows = auditLogRepository.findAll().stream()
                .filter(r -> user.getId().equals(r.getTargetId()))
                .toList();

        assertEquals(1, rows.size(), "dung mot dong cho mot luot doi mat khau");
        AuditLog row = rows.get(0);
        assertEquals("auth.password_changed", row.getAction());
        assertEquals("User", row.getTargetType());
        assertEquals(user.getId(), row.getActorUserId());
        assertNull(row.getWorkspaceId(), "doi mat khau la hanh dong cap tai khoan");
        assertNull(row.getProfileId(), "khong thuoc profile nao");
    }

    /** Lượt sai mật khẩu KHÔNG được ghi dòng audit "đã đổi" — nếu không, audit nói dối. */
    @Test
    void changePassword_failedAttempt_writesNoPasswordChangedAuditRow() throws Exception {
        User user = newUserWithPassword("c9_fail");

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("SaiHoanToan@2026x", NEW_PASSWORD)))
                .andExpect(status().isBadRequest());

        assertTrue(auditLogRepository.findAll().stream()
                        .noneMatch(r -> user.getId().equals(r.getTargetId())
                                && "auth.password_changed".equals(r.getAction())),
                "khong duoc ghi audit 'da doi' cho mot luot that bai");
    }

    // ───────────────────────────────────────────────── C7 · rate limit

    /**
     * C7 / D11 — trần 10 lượt/giờ theo người gọi. Test bắn toàn lượt SAI mật khẩu hiện tại: đó
     * chính là hình dạng tấn công mà trần này tồn tại để chặn, và nó ghim luôn điều
     * {@code RateLimitService} đã ghi — bộ đếm tăng cho mọi lượt, không chỉ lượt thành công.
     */
    @Test
    void changePassword_isRateLimitedPerUser_countingFailedAttemptsToo() throws Exception {
        User user = newUserWithPassword("c7_rl");
        String token = bearerFor(user);

        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/api/v1/users/me/password")
                            .with(csrf()).header("Authorization", token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("SaiHoanToan@2026x", NEW_PASSWORD)))
                    .andExpect(status().isBadRequest());
        }

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CURRENT_PASSWORD, NEW_PASSWORD)))
                .andExpect(status().isTooManyRequests());

        assertEquals(0, userRepository.findById(user.getId()).orElseThrow().getSessionVersion(),
                "luot bi tran chan phai dung TRUOC moi thay doi du lieu");
    }

    // ───────────────────────────────────────────────── D3 · không chạm người khác

    /**
     * Hệ cũ có HAI lỗ liên tiếp ở đúng hàm này ("AUDIT R3" rồi "AUDIT R4 — BLOCKER"), lỗ thứ hai là
     * bản vá của lỗ thứ nhất bỏ sót đường GHI: kiểm mật khẩu trên hàng kẻ gọi, ghi hash mới lên hàng
     * nạn nhân. Test ném đúng những cái tên đó vào thân request rồi chứng minh nạn nhân nguyên vẹn.
     */
    @Test
    void changePassword_cannotTouchAnotherUser_evenWhenBodyCarriesTheirId() throws Exception {
        User attacker = newUserWithPassword("c_idor_attacker");
        User victim = newUserWithPassword("c_idor_victim");
        String victimHashBefore = victim.getPassword();

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(attacker))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + victim.getId() + "\","
                                + "\"id\":\"" + victim.getId() + "\","
                                + "\"currentPassword\":\"" + CURRENT_PASSWORD + "\","
                                + "\"newPassword\":\"" + NEW_PASSWORD + "\"}"))
                .andExpect(status().isOk());

        User victimAfter = userRepository.findById(victim.getId()).orElseThrow();
        assertEquals(victimHashBefore, victimAfter.getPassword(), "mat khau nan nhan KHONG duoc doi");
        assertEquals(0, victimAfter.getSessionVersion(), "nan nhan KHONG duoc bi da khoi thiet bi");

        assertTrue(passwordEncoder.matches(NEW_PASSWORD,
                        userRepository.findById(attacker.getId()).orElseThrow().getPassword()),
                "luot ghi phai roi vao chinh ke goi");
    }

    @Test
    void changePassword_withoutAuthentication_isRejected() throws Exception {
        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CURRENT_PASSWORD, NEW_PASSWORD)))
                .andExpect(status().isUnauthorized());
    }

    /** Mật khẩu mới phải dùng được để đăng nhập thật — vòng tròn khép kín. */
    @Test
    void changePassword_thenLoginWithTheNewPassword_succeeds() throws Exception {
        User user = newUserWithPassword("c_login");

        mockMvc.perform(post("/api/v1/users/me/password")
                        .with(csrf()).header("Authorization", bearerFor(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CURRENT_PASSWORD, NEW_PASSWORD)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailOrUsername\":\"" + user.getEmail() + "\","
                                + "\"password\":\"" + NEW_PASSWORD + "\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailOrUsername\":\"" + user.getEmail() + "\","
                                + "\"password\":\"" + CURRENT_PASSWORD + "\"}"))
                .andExpect(status().is4xxClientError());
    }
}
