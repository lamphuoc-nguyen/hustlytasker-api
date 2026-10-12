package xyz.hustlytasker.auth;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.entity.Session;
import xyz.hustlytasker.auth.repository.SessionRepository;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * QA R1 VQ-09 (ACC-13/ACC-19): every refresh issued a new {@code Session} that expired 7 days from "now", so a client refreshing
 * at least once a week stayed signed in forever, and an impersonation session rotated the same way.
 *
 * <p>Owner decision (2026-10-09): a sign-in ends at most {@code app.jwt.absolute-session-days} (default 30) after the real
 * login, carried unchanged through every rotation; the 7-day refresh window slides inside that cap; an impersonation session
 * never outlives its own original expiry; rows written before V77 count from their {@code createdAt}.
 *
 * <p>Time is driven through the application {@link Clock} (frozen per step), the same pattern as
 * {@code AuthCleanupSchedulerIntegrationTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
// print = NONE: a failing MockMvc call would otherwise dump request headers (session cookies, bearer tokens) into the log.
@AutoConfigureMockMvc(print = org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint.NONE)
@Testcontainers
class SessionAbsoluteCapIntegrationTest {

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
    private static final AtomicInteger NEXT_IP = new AtomicInteger();
    private static final ZoneId ZONE = ZoneId.systemDefault();

    @MockitoBean private JavaMailSender javaMailSender;
    @MockitoBean private Clock clock;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UserRepository userRepository;
    @Autowired private SessionRepository sessionRepository;
    @Autowired private JdbcTemplate jdbc;

    /** The moment of the real sign-in in each test; Session timestamps are timestamp(3), hence millisecond precision. */
    private Instant t0;

    private record Device(String access, String refresh) {
    }

    @BeforeEach
    void freezeAtNow() {
        t0 = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        freezeAt(t0);
    }

    private void freezeAt(Instant instant) {
        org.mockito.Mockito.doReturn(instant).when(clock).instant();
        org.mockito.Mockito.doReturn(ZONE).when(clock).getZone();
        org.mockito.Mockito.doAnswer(inv -> Clock.fixed(instant, inv.getArgument(0))).when(clock).withZone(any());
    }

    private void freezeAtDay(long days) {
        freezeAt(t0.plus(Duration.ofDays(days)));
    }

    private LocalDateTime atDay(long days) {
        return LocalDateTime.ofInstant(t0, ZONE).plusDays(days);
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

    private Device webLogin(User user) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "198.51.100." + (NEXT_IP.incrementAndGet() % 250 + 1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailOrUsername\":\"" + user.getUsername() + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return deviceFrom(result);
    }

    private static Device deviceFrom(MvcResult result) {
        Cookie access = result.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE);
        Cookie refresh = result.getResponse().getCookie(CookieUtil.REFRESH_TOKEN_COOKIE);
        assertNotNull(access);
        assertNotNull(refresh);
        return new Device(access.getValue(), refresh.getValue());
    }

    private Device refresh(Device device) throws Exception {
        return refresh(device.refresh());
    }

    private Device refresh(String rawRefresh) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/refresh").cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, rawRefresh)))
                .andExpect(status().isOk())
                .andReturn();
        return deviceFrom(result);
    }

    private int refreshStatus(String rawRefresh) throws Exception {
        return mockMvc.perform(post("/api/auth/refresh").cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, rawRefresh)))
                .andReturn().getResponse().getStatus();
    }

    private Session liveSessionOf(Device device) {
        return sessionRepository.findByRefreshTokenHashAndRevokedAtIsNull(jwtUtil.hashToken(device.refresh())).orElseThrow();
    }

    private LocalDateTime authenticatedAtOf(Device device) {
        return jdbc.queryForObject("SELECT \"authenticatedAt\" FROM \"Session\" WHERE \"refreshTokenHash\" = ?",
                LocalDateTime.class, jwtUtil.hashToken(device.refresh()));
    }

    private Device impersonate(Device admin, User target) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/impersonate").with(csrf())
                        .cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, admin.access()),
                                new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, admin.refresh()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetUserId\":\"" + target.getId() + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return deviceFrom(result);
    }

    // ---- Many rotations stop at the cap -------------------------------------------------------------------------------

    @Test
    void vq09_rotationsStopThirtyDaysAfterTheRealLogin() throws Exception {
        User user = newUser("vq09_rotations", UserRole.USER);
        Device device = webLogin(user);

        for (long day : new long[]{5, 10, 15, 20, 25}) {
            freezeAtDay(day);
            device = refresh(device);
            Session live = liveSessionOf(device);
            assertFalse(live.getExpiresAt().isAfter(atDay(30)),
                    "day " + day + ": a rotation must never reach past 30 days from the real login, got " + live.getExpiresAt());
            assertEquals(atDay(0), authenticatedAtOf(device), "day " + day + ": the real login time is carried unchanged");
        }
        // The 7-day sliding window from day 25 would end on day 32: it is clipped to the cap.
        assertEquals(atDay(30), liveSessionOf(device).getExpiresAt());

        freezeAtDay(30);
        assertEquals(401, refreshStatus(device.refresh()), "at the cap the user has to sign in again");
    }

    @Test
    void vq09_withinTheCapTheRefreshWindowStillSlidesSevenDays() throws Exception {
        User user = newUser("vq09_sliding", UserRole.USER);
        Device device = webLogin(user);
        assertEquals(atDay(7), liveSessionOf(device).getExpiresAt());

        freezeAtDay(6);
        device = refresh(device);
        assertEquals(atDay(13), liveSessionOf(device).getExpiresAt());
    }

    // ---- Impersonation does not extend -------------------------------------------------------------------------------

    @Test
    void vq09_anImpersonationSessionNeverOutlivesItsOwnOriginalExpiry() throws Exception {
        User admin = newUser("vq09_imp_admin", UserRole.ADMIN);
        User victim = newUser("vq09_imp_victim", UserRole.USER);
        Device impersonation = impersonate(webLogin(admin), victim);
        assertEquals(atDay(7), liveSessionOf(impersonation).getExpiresAt());

        freezeAtDay(3);
        impersonation = refresh(impersonation);
        assertEquals(atDay(7), liveSessionOf(impersonation).getExpiresAt(), "a rotation on day 3 must not push it to day 10");

        freezeAtDay(6);
        impersonation = refresh(impersonation);
        assertEquals(atDay(7), liveSessionOf(impersonation).getExpiresAt());

        freezeAt(t0.plus(Duration.ofDays(7)).plusSeconds(60));
        assertEquals(401, refreshStatus(impersonation.refresh()));
    }

    /** Impersonate + revert hands the admin a new session: it must still end where the admin's own sign-in ends. */
    @Test
    void vq09_impersonateAndRevertDoNotResetTheAdminsOwnCap() throws Exception {
        User admin = newUser("vq09_revert_admin", UserRole.ADMIN);
        User victim = newUser("vq09_revert_victim", UserRole.USER);
        Device adminDevice = webLogin(admin);
        for (long day : new long[]{5, 10, 15, 20}) {
            freezeAtDay(day);
            adminDevice = refresh(adminDevice);
        }

        Device impersonation = impersonate(adminDevice, victim);
        assertFalse(liveSessionOf(impersonation).getExpiresAt().isAfter(atDay(27)));

        freezeAtDay(21);
        MvcResult reverted = mockMvc.perform(post("/api/auth/impersonate/revert").with(csrf())
                        .cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, impersonation.access()),
                                new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, impersonation.refresh())))
                .andExpect(status().isOk())
                .andReturn();
        Device adminAgain = deviceFrom(reverted);
        assertEquals(atDay(0), authenticatedAtOf(adminAgain), "the admin's real login time survives the impersonation");

        freezeAtDay(27);
        adminAgain = refresh(adminAgain);
        assertEquals(atDay(30), liveSessionOf(adminAgain).getExpiresAt());

        freezeAtDay(30);
        assertEquals(401, refreshStatus(adminAgain.refresh()));
    }

    // ---- Sessions written before V77 ----------------------------------------------------------------------------------

    private String legacySession(User user, LocalDateTime createdAt, LocalDateTime expiresAt) {
        String raw = jwtUtil.generateRandomRefreshToken();
        sessionRepository.save(Session.builder()
                .userId(user.getId())
                .refreshTokenHash(jwtUtil.hashToken(raw))
                .clientType(ClientType.WEB)
                .createdAt(createdAt)
                .expiresAt(expiresAt)
                .build());
        return raw;
    }

    @Test
    void vq09_aSessionFromBeforeTheChangeCountsItsCapFromItsCreatedAt() throws Exception {
        User user = newUser("vq09_legacy", UserRole.USER);

        String tooOld = legacySession(user, atDay(-31), atDay(1));
        assertEquals(401, refreshStatus(tooOld), "a pre-V77 session created 31 days ago is past the cap even though it has not expired");

        Device device = refresh(legacySession(user, atDay(-10), atDay(1)));
        assertEquals(atDay(7), liveSessionOf(device).getExpiresAt());
        assertEquals(atDay(-10), authenticatedAtOf(device));

        freezeAtDay(6);
        device = refresh(device);
        freezeAtDay(12);
        device = refresh(device);
        freezeAtDay(18);
        device = refresh(device);
        assertEquals(atDay(20), liveSessionOf(device).getExpiresAt(), "30 days after the legacy row's createdAt (day -10)");

        freezeAtDay(20);
        assertEquals(401, refreshStatus(device.refresh()));
    }
}
