package xyz.hustlytasker.auth;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.entity.PasswordResetOTP;
import xyz.hustlytasker.auth.entity.Session;
import xyz.hustlytasker.auth.repository.PasswordResetOTPRepository;
import xyz.hustlytasker.auth.repository.SessionRepository;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AF Giai đoạn E2–E4 (OPEN_ITEMS N48 (2), Q-AF-1 = (a), D-AF-17, D-AF-19) — quản trị user của ADMIN hệ thống,
 * {@code /api/v1/admin/users}.
 *
 * <h2>Không có đặc tả hệ cũ để chép</h2>
 * Mọi luồng quản trị user ở hệ cũ là code chết (AF-1, checklist §2.2); các test dưới ghim luật đã chốt ở checklist, chỉ mượn
 * TÊN action audit của {@code user-actions.ts} ({@code user.deactivated}, {@code user.reactivated},
 * {@code auth.admin_force_reset_triggered}).
 *
 * <h2>Khoá phải có hiệu lực ở mọi cửa cùng lúc</h2>
 * Một lượt khoá chỉ đổi cột {@code role} là chưa khoá gì: access token còn hạn và refresh token của thiết bị khác vẫn sống.
 * {@link #lock_shutsEveryDoorAtOnce} đi qua đủ ba cửa bằng request thật — cùng lý lẽ C10 của
 * {@code ChangePasswordIntegrationTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class UserAdminIntegrationTest {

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

    private static final String BASE = "/api/v1/admin/users";
    private static final String PASSWORD = "OldPass@2026x";

    @MockitoBean private JavaMailSender javaMailSender;
    @MockitoBean private EmailService emailService;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UserRepository userRepository;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private PasswordResetOTPRepository passwordResetOTPRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbcTemplate;

    // ───────────────────────────────────────────────── helpers

    /** Đọc thẳng cột (V26) bằng SQL — test biên dịch và đỏ đúng lý do cả trước khi entity có field. */
    private String roleBeforeLock(User user) {
        return jdbcTemplate.queryForObject(
                "SELECT \"roleBeforeLock\"::text FROM \"User\" WHERE id = ?", String.class, user.getId());
    }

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

    private User reload(User user) {
        return userRepository.findById(user.getId()).orElseThrow();
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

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

    private MockHttpServletRequestBuilder lock(String userId, User admin) {
        return post(BASE + "/" + userId + "/lock").with(csrf()).header("Authorization", bearerFor(admin));
    }

    private MockHttpServletRequestBuilder unlock(String userId, User admin, String body) {
        return post(BASE + "/" + userId + "/unlock").with(csrf()).header("Authorization", bearerFor(admin))
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private MockHttpServletRequestBuilder passwordReset(String userId, User admin) {
        return post(BASE + "/" + userId + "/password-reset").with(csrf()).header("Authorization", bearerFor(admin));
    }

    private MockHttpServletRequestBuilder login(User user) {
        return post("/api/auth/login").with(csrf())
                .header("X-Forwarded-For", "198.51.100." + ThreadLocalRandom.current().nextInt(1, 255))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"emailOrUsername\":\"" + user.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}");
    }

    private long auditRows(String action, String actorId, String targetId) {
        return auditLogRepository.findAll().stream()
                .filter(r -> action.equals(r.getAction()) && actorId.equals(r.getActorUserId())
                        && targetId.equals(r.getTargetId()))
                .count();
    }

    // ───────────────────────────────────────────────── E1 · guard

    /** Guard chạy TRƯỚC mọi lượt đọc đích ⇒ id bịa cũng 403 chung, không 404 — không có máy dò tài khoản. */
    @Test
    void everyRoute_rejectsAnOrdinaryUserWithAGenericForbidden_evenForAMadeUpId() throws Exception {
        User user = newUser("e2_guard_user", UserRole.USER);
        User target = newUser("e2_guard_target", UserRole.USER);
        String madeUp = UUID.randomUUID().toString();

        List<MockHttpServletRequestBuilder> calls = List.of(
                get(BASE).header("Authorization", bearerFor(user)),
                lock(target.getId(), user),
                lock(madeUp, user),
                unlock(target.getId(), user, "{\"role\":\"USER\"}"),
                passwordReset(target.getId(), user),
                passwordReset(madeUp, user));
        for (MockHttpServletRequestBuilder call : calls) {
            mockMvc.perform(call).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(403));
        }
        assertEquals(UserRole.USER, reload(target).getRole());
        verify(emailService, never()).sendOtpEmail(eq(target.getEmail()), anyString());
    }

    // ───────────────────────────────────────────────── E2 · tìm / liệt kê

    @Test
    void list_matchesEmailUsernameOrDisplayNameIgnoringCase_andNeverExposesSecrets() throws Exception {
        User admin = newUser("e2_list_admin", UserRole.ADMIN);
        String marker = "mk" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        User byDisplayName = newUser("e2_list_dn", UserRole.USER);
        byDisplayName.setDisplayName("Nguyễn " + marker);
        byDisplayName.setPaymentAccountNum("0123456789");
        userRepository.save(byDisplayName);
        User byEmail = userRepository.save(User.builder()
                .username("e2_list_em_" + UUID.randomUUID()).email(marker + "@example.com")
                .password(passwordEncoder.encode(PASSWORD)).role(UserRole.CLIENT).emailVerified(true).sessionVersion(0).build());

        mockMvc.perform(get(BASE).param("q", "  " + marker.toUpperCase() + " ").header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].password").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].paymentAccountNum").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].sessionVersion").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].googleId").doesNotExist())
                .andExpect(jsonPath("$.data.items[?(@.id == '" + byDisplayName.getId() + "')]").exists())
                .andExpect(jsonPath("$.data.items[?(@.id == '" + byEmail.getId() + "')].role").value("CLIENT"));

        mockMvc.perform(get(BASE).param("q", marker).param("role", "CLIENT").header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].id").value(byEmail.getId()));
    }

    /** {@code %} và {@code _} là chữ, không phải ký tự đại diện: "a%b" không được khớp "axb". */
    @Test
    void list_treatsLikeWildcardsLiterally() throws Exception {
        User admin = newUser("e2_like_admin", UserRole.ADMIN);
        String marker = "lk" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        User literal = userRepository.save(User.builder().username(marker + "_a%b").email(marker + "1@example.com")
                .password(passwordEncoder.encode(PASSWORD)).role(UserRole.USER).emailVerified(true).sessionVersion(0).build());
        userRepository.save(User.builder().username(marker + "xaxb").email(marker + "2@example.com")
                .password(passwordEncoder.encode(PASSWORD)).role(UserRole.USER).emailVerified(true).sessionVersion(0).build());

        mockMvc.perform(get(BASE).param("q", marker + "_a%b").header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].id").value(literal.getId()));
    }

    @Test
    void list_clampsThePageSize_andRejectsAnOverlongQuery() throws Exception {
        User admin = newUser("e2_page_admin", UserRole.ADMIN);

        mockMvc.perform(get(BASE).param("size", "100000").param("page", "0").header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pageSize").value(100))
                .andExpect(jsonPath("$.data.currentPage").value(1));

        mockMvc.perform(get(BASE).param("q", "x".repeat(101)).header("Authorization", bearerFor(admin)))
                .andExpect(status().isBadRequest());
    }

    // ───────────────────────────────────────────────── E2/E3 · khoá

    @Test
    void lock_shutsEveryDoorAtOnce() throws Exception {
        User admin = newUser("e2_lock_admin", UserRole.ADMIN);
        User target = newUser("e2_lock_target", UserRole.USER);
        String liveToken = bearerFor(target);
        String otherDevice = openSession(target);

        mockMvc.perform(lock(target.getId(), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("LOCKED"))
                .andExpect(jsonPath("$.data.roleBeforeLock").value("USER"));

        User locked = reload(target);
        assertEquals(UserRole.LOCKED, locked.getRole());
        assertEquals("USER", roleBeforeLock(target));
        assertEquals(1, locked.getSessionVersion());

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", liveToken)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/refresh").with(csrf())
                        .cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, otherDevice)))
                .andExpect(status().isUnauthorized());
        Session session = sessionRepository.findByRefreshTokenHash(jwtUtil.hashToken(otherDevice)).orElseThrow();
        assertNotNull(session.getRevokedAt());
        mockMvc.perform(login(target)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(1003));

        assertEquals(1, auditRows("user.deactivated", admin.getId(), target.getId()));
    }

    /** Người gọi luôn là ADMIN, nên "không khoá ADMIN" gồm luôn "không tự khoá mình". */
    @Test
    void lock_refusesAnotherAdminAndTheCallerThemself() throws Exception {
        User admin = newUser("e3_admin", UserRole.ADMIN);
        User otherAdmin = newUser("e3_other_admin", UserRole.ADMIN);

        mockMvc.perform(lock(otherAdmin.getId(), admin))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1345));
        mockMvc.perform(lock(admin.getId(), admin))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1345));

        assertEquals(UserRole.ADMIN, reload(otherAdmin).getRole());
        assertEquals(UserRole.ADMIN, reload(admin).getRole());
    }

    /** Lượt khoá thứ hai không được ghi "roleBeforeLock = LOCKED" — nếu ghi, role gốc mất vĩnh viễn. */
    @Test
    void lock_twice_isANoOpThatKeepsTheOriginalRole() throws Exception {
        User admin = newUser("e3_twice_admin", UserRole.ADMIN);
        User target = newUser("e3_twice_target", UserRole.CLIENT);

        mockMvc.perform(lock(target.getId(), admin)).andExpect(status().isOk());
        mockMvc.perform(lock(target.getId(), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("LOCKED"))
                .andExpect(jsonPath("$.data.roleBeforeLock").value("CLIENT"));

        User after = reload(target);
        assertEquals("CLIENT", roleBeforeLock(target));
        assertEquals(1, after.getSessionVersion());
        assertEquals(1, auditRows("user.deactivated", admin.getId(), target.getId()));
    }

    @Test
    void lock_ofAnUnknownUser_is1001() throws Exception {
        User admin = newUser("e3_unknown_admin", UserRole.ADMIN);

        mockMvc.perform(lock(UUID.randomUUID().toString(), admin))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1001));
    }

    // ───────────────────────────────────────────────── E2/E3 · mở khoá

    // OC B6: target đổi CLIENT → USER — CLIENT nay không đăng nhập được (Q-OC-6 = b), nên "mở khoá rồi đăng nhập lại" chỉ
    // còn nghĩa với role đăng nhập được. Nhánh CLIENT có test riêng ngay dưới.
    @Test
    void unlock_restoresTheRoleTheAccountHadBeforeTheLock() throws Exception {
        User admin = newUser("e2_unlock_admin", UserRole.ADMIN);
        User target = newUser("e2_unlock_target", UserRole.USER);
        mockMvc.perform(lock(target.getId(), admin)).andExpect(status().isOk());

        mockMvc.perform(unlock(target.getId(), admin, "{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("USER"))
                .andExpect(jsonPath("$.data.roleBeforeLock").doesNotExist());

        assertNull(roleBeforeLock(target));
        mockMvc.perform(login(target)).andExpect(status().isOk());
        assertEquals(1, auditRows("user.reactivated", admin.getId(), target.getId()));
    }

    /** OC B6 (Q-OC-6 = b): mở khoá không còn trả tài khoản về CLIENT — role đó không đăng nhập được, admin phải chọn USER. */
    @Test
    void unlock_neverRestoresTheClientRole_neitherExplicitlyNorFromRoleBeforeLock() throws Exception {
        User admin = newUser("b6_unlock_admin", UserRole.ADMIN);
        User formerClient = newUser("b6_unlock_client", UserRole.CLIENT);
        mockMvc.perform(lock(formerClient.getId(), admin)).andExpect(status().isOk());

        mockMvc.perform(unlock(formerClient.getId(), admin, "{\"role\":\"CLIENT\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(unlock(formerClient.getId(), admin, "{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1346));
        assertEquals(UserRole.LOCKED, reload(formerClient).getRole());

        mockMvc.perform(unlock(formerClient.getId(), admin, "{\"role\":\"USER\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value("USER"));
    }

    /** Hàng do script hệ cũ khoá không có roleBeforeLock ⇒ admin phải chọn (D-AF-17). */
    @Test
    void unlock_ofARowLockedOutsideThisEndpoint_requiresAnExplicitRole() throws Exception {
        User admin = newUser("e2_legacy_admin", UserRole.ADMIN);
        User legacy = newUser("e2_legacy_locked", UserRole.LOCKED);

        mockMvc.perform(unlock(legacy.getId(), admin, "{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1346));
        assertEquals(UserRole.LOCKED, reload(legacy).getRole());

        mockMvc.perform(unlock(legacy.getId(), admin, "{\"role\":\"USER\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value("USER"));
    }

    /** Không có đường nâng quyền hệ thống nào qua mở khoá. */
    @Test
    void unlock_refusesToGrantAnAdministrativeRole() throws Exception {
        User admin = newUser("e3_escalate_admin", UserRole.ADMIN);
        User legacy = newUser("e3_escalate_locked", UserRole.LOCKED);

        mockMvc.perform(unlock(legacy.getId(), admin, "{\"role\":\"ADMIN\"}")).andExpect(status().isBadRequest());
        mockMvc.perform(unlock(legacy.getId(), admin, "{\"role\":\"AGENCY_ADMIN\"}")).andExpect(status().isBadRequest());

        assertEquals(UserRole.LOCKED, reload(legacy).getRole());
    }

    @Test
    void unlock_ofAnAccountThatIsNotLocked_isANoOp() throws Exception {
        User admin = newUser("e3_notlocked_admin", UserRole.ADMIN);
        User target = newUser("e3_notlocked_target", UserRole.USER);

        // OC B6: body đổi CLIENT → USER — CLIENT không còn là role mở khoá hợp lệ (400 trước khi tới nhánh no-op); mệnh đề của test
        // là "tài khoản không khoá thì mở khoá không làm gì", không phụ thuộc role nào được gửi.
        mockMvc.perform(unlock(target.getId(), admin, "{\"role\":\"USER\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value("USER"));

        assertEquals(UserRole.USER, reload(target).getRole());
        assertEquals(0, auditRows("user.reactivated", admin.getId(), target.getId()));
    }

    /**
     * Khoá phải đá phiên VĨNH VIỄN, không chỉ trong lúc khoá. Cửa refresh của E0 đã tự từ chối (và thu hồi) phiên của tài khoản
     * LOCKED, nên thiếu {@code revokeAllByUserId} hoặc thiếu bump {@code sessionVersion} thì không test "đang khoá" nào đỏ — lỗ
     * chỉ lộ ra SAU khi mở khoá: refresh token và access token của thiết bị cũ sống lại như chưa từng bị khoá.
     */
    @Test
    void unlock_doesNotReviveSessionsOrTokensFromBeforeTheLock() throws Exception {
        User admin = newUser("e3_revive_admin", UserRole.ADMIN);
        User target = newUser("e3_revive_target", UserRole.USER);
        String oldToken = bearerFor(target);
        String oldDevice = openSession(target);

        mockMvc.perform(lock(target.getId(), admin)).andExpect(status().isOk());
        mockMvc.perform(unlock(target.getId(), admin, "{}")).andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", oldToken)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/refresh").with(csrf())
                        .cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, oldDevice)))
                .andExpect(status().isUnauthorized());
        // Đối chứng: tài khoản đã mở thật — đăng nhập mới vẫn được.
        mockMvc.perform(login(target)).andExpect(status().isOk());
    }

    // ───────────────────────────────────────────────── E2 · gửi OTP đặt lại mật khẩu hộ

    @Test
    void passwordReset_sendsAnOtpToTheAccountOwner_withoutKillingTheirSessions() throws Exception {
        User admin = newUser("e2_reset_admin", UserRole.ADMIN);
        User target = newUser("e2_reset_target", UserRole.USER);

        mockMvc.perform(passwordReset(target.getId(), admin)).andExpect(status().isOk());

        List<PasswordResetOTP> active = passwordResetOTPRepository.findAll().stream()
                .filter(o -> target.getId().equals(o.getUserId()) && o.getConsumedAt() == null && o.getInvalidatedAt() == null)
                .toList();
        assertEquals(1, active.size());
        verify(emailService).sendOtpEmail(eq(target.getEmail()), anyString());
        assertEquals(0, reload(target).getSessionVersion());
        assertEquals(1, auditRows("auth.admin_force_reset_triggered", admin.getId(), target.getId()));
    }

    @Test
    void passwordReset_isUnavailableForALockedOrAnEmaillessAccount() throws Exception {
        User admin = newUser("e2_reset_na_admin", UserRole.ADMIN);
        User locked = newUser("e2_reset_na_locked", UserRole.LOCKED);
        User emailless = userRepository.save(User.builder().username("e2_reset_na_noemail_" + UUID.randomUUID())
                .password(passwordEncoder.encode(PASSWORD)).role(UserRole.USER).emailVerified(false).sessionVersion(0).build());

        mockMvc.perform(passwordReset(locked.getId(), admin))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1347));
        mockMvc.perform(passwordReset(emailless.getId(), admin))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1347));

        verify(emailService, never()).sendOtpEmail(eq(locked.getEmail()), anyString());
    }

    // ───────────────────────────────────────────────── AF-15 · lượt ghi cũ không được mở khoá

    /**
     * AF-15 / D-AF-19, tất định: một transaction đọc {@code User} TRƯỚC lượt khoá (đúng thứ {@code login} làm ở
     * {@code AuthServiceImpl.login}), lượt khoá commit ở một luồng khác, rồi transaction kia đổi {@code lastLoginAt} và
     * commit. Không có {@code @DynamicUpdate}, Hibernate ghi lại MỌI cột từ ảnh chụp cũ ⇒ {@code role} quay về USER — khoá
     * biến mất im lặng. Lượt đọc là SELECT thường nên không giữ khoá hàng: lệnh khoá không phải chờ, không có deadlock.
     */
    @Test
    void aWriteThatReadTheRowBeforeTheLock_cannotUndoItWhenItFlushes() {
        User admin = newUser("af15_admin", UserRole.ADMIN);
        User target = newUser("af15_target", UserRole.USER);

        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            User stale = userRepository.findById(target.getId()).orElseThrow();
            CompletableFuture.runAsync(() -> {
                try {
                    mockMvc.perform(lock(target.getId(), admin)).andExpect(status().isOk());
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }).join();
            stale.setLastLoginAt(LocalDateTime.now());
        });

        assertEquals(UserRole.LOCKED, reload(target).getRole());
    }
}
