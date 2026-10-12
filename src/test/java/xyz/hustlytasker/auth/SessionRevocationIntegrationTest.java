package xyz.hustlytasker.auth;

import com.jayway.jsonpath.JsonPath;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * QA R1 VQ-08 (ACC-07): an access token copied before logout kept reading data after logout, because logout only revoked the
 * refresh {@code Session} and nothing tied the 15-minute access token to it. Same probe as
 * {@code QA-OUTPUT/tests/local_read_probe.py}, through the real filter chain: sign in, keep the access cookie, sign out, replay.
 *
 * <p>Owner decision (2026-10-09): the access token names its sign-in (claim {@code sid}); logout ends only THAT sign-in, "Sign out
 * everywhere" ends all of them, tokens minted before the change (no {@code sid}) live out their own 15 minutes and never longer,
 * and impersonation tokens follow the same rule.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
// print = NONE: a failing MockMvc call would otherwise dump request headers (session cookies, bearer tokens) into the log.
@AutoConfigureMockMvc(print = org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint.NONE)
@Testcontainers
class SessionRevocationIntegrationTest {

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
    /** Login is capped at 10 a minute per IP: every sign-in comes from its own documentation address (RFC 5737). */
    private static final AtomicInteger NEXT_IP = new AtomicInteger();

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;

    @Value("${app.jwt.secret}")
    private String jwtSecret;

    private record Device(String access, String refresh) {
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

    private static String nextIp() {
        return "198.51.100." + (NEXT_IP.incrementAndGet() % 250 + 1);
    }

    private static String loginBody(User user) {
        return "{\"emailOrUsername\":\"" + user.getUsername() + "\",\"password\":\"" + PASSWORD + "\"}";
    }

    private Device webLogin(User user) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").header("X-Forwarded-For", nextIp())
                        .contentType(MediaType.APPLICATION_JSON).content(loginBody(user)))
                .andExpect(status().isOk())
                .andReturn();
        return deviceFrom(result);
    }

    private static Device deviceFrom(MvcResult result) {
        Cookie access = result.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE);
        Cookie refresh = result.getResponse().getCookie(CookieUtil.REFRESH_TOKEN_COOKIE);
        assertNotNull(access, "the response must set the access cookie");
        assertNotNull(refresh, "the response must set the refresh cookie");
        return new Device(access.getValue(), refresh.getValue());
    }

    private Device webRefresh(Device device) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/refresh")
                        .cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, device.refresh())))
                .andExpect(status().isOk())
                .andReturn();
        return deviceFrom(result);
    }

    private int refreshStatus(String rawRefresh) throws Exception {
        return mockMvc.perform(post("/api/auth/refresh").cookie(new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, rawRefresh)))
                .andReturn().getResponse().getStatus();
    }

    private void webLogout(Device device) throws Exception {
        mockMvc.perform(post("/api/auth/logout").with(csrf())
                        .cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, device.access()),
                                new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, device.refresh())))
                .andExpect(status().isOk());
    }

    /** {@code GET /api/v1/users/me} with only the access cookie — exactly what the QA probe replays. */
    private int meWithCookie(String access) throws Exception {
        return mockMvc.perform(get("/api/v1/users/me").cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, access)))
                .andReturn().getResponse().getStatus();
    }

    private int meWithBearer(String access) throws Exception {
        return mockMvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + access))
                .andReturn().getResponse().getStatus();
    }

    private String signedToken(User user, Instant issuedAt, Instant expiresAt, String sid) {
        var builder = Jwts.builder()
                .subject(user.getId())
                .claim("role", user.getRole().name())
                .claim("sessionVersion", user.getSessionVersion())
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(expiresAt));
        if (sid != null) {
            builder.claim("sid", sid);
        }
        return builder.signWith(Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8))).compact();
    }

    // ---- The QA probe ----------------------------------------------------------------------------------------------

    @Test
    void vq08_aCopiedAccessCookieStopsWorkingRightAfterLogout() throws Exception {
        User user = newUser("vq08_probe", UserRole.USER);
        Device device = webLogin(user);
        assertEquals(200, meWithCookie(device.access()), "precondition: the fresh access cookie works");

        webLogout(device);

        assertEquals(401, meWithCookie(device.access()), "the access cookie copied before logout must be refused after it");
        assertEquals(401, refreshStatus(device.refresh()), "and the refresh token of that sign-in is dead too");
    }

    @Test
    void vq08_aMobileBearerTokenStopsWorkingAfterMobileLogout() throws Exception {
        User user = newUser("vq08_mobile", UserRole.USER);
        String body = mockMvc.perform(post("/api/mobile/auth/login").header("X-Forwarded-For", nextIp())
                        .contentType(MediaType.APPLICATION_JSON).content(loginBody(user)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String access = JsonPath.read(body, "$.data.accessToken");
        String refresh = JsonPath.read(body, "$.data.refreshToken");
        assertEquals(200, meWithBearer(access));

        mockMvc.perform(post("/api/mobile/auth/logout").header("Authorization", "Bearer " + access)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh + "\"}"))
                .andExpect(status().isOk());

        assertEquals(401, meWithBearer(access));
    }

    // ---- One device vs every device --------------------------------------------------------------------------------

    @Test
    void vq08_logoutOnOneDeviceKeepsTheOtherDeviceSignedIn() throws Exception {
        User user = newUser("vq08_two_devices", UserRole.USER);
        Device laptop = webLogin(user);
        Device phone = webLogin(user);

        webLogout(laptop);

        assertEquals(401, meWithCookie(laptop.access()), "the device that signed out is out");
        assertEquals(200, meWithCookie(phone.access()), "the other device stays signed in");
        Device phoneLater = webRefresh(phone);
        assertEquals(200, meWithCookie(phoneLater.access()), "and keeps refreshing");
    }

    @Test
    void vq08_signOutEverywhereEndsEveryDevice() throws Exception {
        User user = newUser("vq08_everywhere", UserRole.USER);
        Device laptop = webLogin(user);
        Device phone = webLogin(user);

        mockMvc.perform(post("/api/auth/logout-all-devices").with(csrf())
                        .cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, laptop.access()),
                                new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, laptop.refresh())))
                .andExpect(status().isOk());

        assertEquals(401, meWithCookie(laptop.access()));
        assertEquals(401, meWithCookie(phone.access()));
        assertEquals(401, refreshStatus(phone.refresh()));
    }

    /**
     * Rotation is not a logout: the browser's tabs share one cookie jar and may still be sending the previous access token while
     * a refresh lands (see {@code lib/api/client.ts} in the web app), so that token stays good until its own expiry. Logout then
     * ends both, since they belong to the same sign-in.
     */
    @Test
    void vq08_refreshKeepsTheSameSignInsEarlierAccessToken_butLogoutEndsBoth() throws Exception {
        User user = newUser("vq08_rotation", UserRole.USER);
        Device first = webLogin(user);
        Device rotated = webRefresh(first);

        assertEquals(200, meWithCookie(first.access()));
        assertEquals(200, meWithCookie(rotated.access()));

        webLogout(rotated);

        assertEquals(401, meWithCookie(first.access()));
        assertEquals(401, meWithCookie(rotated.access()));
    }

    // ---- Re-signed tokens --------------------------------------------------------------------------------------------

    /** {@code POST /api/v1/profiles/select} re-signs the access token: the new one must stay tied to the same sign-in. */
    @Test
    void vq08_theTokenReSignedByAProfileSwitchDiesWithItsSignIn() throws Exception {
        User user = newUser("vq08_profile_switch", UserRole.USER);
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(user.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Device device = webLogin(user);

        MvcResult switched = mockMvc.perform(post("/api/v1/profiles/select").with(csrf())
                        .cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, device.access()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profileId\":\"" + profile.getId() + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String switchedAccess = switched.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE).getValue();
        assertEquals(200, meWithCookie(switchedAccess));

        webLogout(device);

        assertEquals(401, meWithCookie(switchedAccess),
                "a profile switch must not mint a token that outlives the sign-in it came from");
    }

    // ---- Tokens minted before the change (no sid) ------------------------------------------------------------------

    @Test
    void vq08_aTokenWithoutSid_isAcceptedOnlyWithinItsOwnFifteenMinutes() throws Exception {
        User user = newUser("vq08_legacy", UserRole.USER);
        Instant now = Instant.now();

        assertEquals(200, meWithBearer(jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), 0)),
                "a token minted before this change keeps working while it is young");
        assertEquals(401, meWithBearer(signedToken(user, now.minus(Duration.ofMinutes(20)), now.minus(Duration.ofMinutes(5)), null)),
                "an expired one does not");
        assertEquals(401, meWithBearer(signedToken(user, now.minus(Duration.ofMinutes(16)), now.plus(Duration.ofHours(1)), null)),
                "and a sid-less token is never good for longer than one access-token lifetime from its issue time");
    }

    @Test
    void vq08_aTokenNamingASignInThatDoesNotExistIsRefused() throws Exception {
        User user = newUser("vq08_unknown_sid", UserRole.USER);
        Instant now = Instant.now();

        assertEquals(401, meWithBearer(signedToken(user, now, now.plus(Duration.ofMinutes(15)), UUID.randomUUID().toString())));
    }

    // ---- Impersonation follows the same rule ------------------------------------------------------------------------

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

    @Test
    void vq08_logoutDuringImpersonationEndsTheImpersonationToken() throws Exception {
        User admin = newUser("vq08_imp_admin", UserRole.ADMIN);
        User victim = newUser("vq08_imp_victim", UserRole.USER);
        Device impersonation = impersonate(webLogin(admin), victim);
        assertEquals(200, meWithCookie(impersonation.access()));

        webLogout(impersonation);

        assertEquals(401, meWithCookie(impersonation.access()));
    }

    @Test
    void vq08_revertEndsTheImpersonationToken_andTheAdminsNewTokenWorks() throws Exception {
        User admin = newUser("vq08_revert_admin", UserRole.ADMIN);
        User victim = newUser("vq08_revert_victim", UserRole.USER);
        Device impersonation = impersonate(webLogin(admin), victim);

        MvcResult reverted = mockMvc.perform(post("/api/auth/impersonate/revert").with(csrf())
                        .cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, impersonation.access()),
                                new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, impersonation.refresh())))
                .andExpect(status().isOk())
                .andReturn();
        Device adminAgain = deviceFrom(reverted);

        assertEquals(401, meWithCookie(impersonation.access()), "a copied impersonation token must not outlive the revert");
        assertEquals(200, meWithCookie(adminAgain.access()));
    }

    // ---- Round-3 review (r3-final): what the first VQ-08/VQ-09 fix still let through ----------------------------------

    private void logoutAllDevices(Device device) throws Exception {
        mockMvc.perform(post("/api/auth/logout-all-devices").with(csrf())
                        .cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, device.access()),
                                new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, device.refresh())))
                .andExpect(status().isOk());
    }

    private Device revert(Device impersonation) throws Exception {
        return deviceFrom(mockMvc.perform(post("/api/auth/impersonate/revert").with(csrf())
                        .cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, impersonation.access()),
                                new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, impersonation.refresh())))
                .andExpect(status().isOk())
                .andReturn());
    }

    /**
     * An impersonation row carries the VICTIM's userId (the admin only in {@code impersonatorId}), so "revoke every session of
     * the admin" never reached it: with stolen admin credentials, an impersonation outlived the real admin's sign-out everywhere.
     */
    @Test
    void r3_adminSignOutEverywhereEndsTheImpersonationsTheyStarted() throws Exception {
        User admin = newUser("r3_imp_all_admin", UserRole.ADMIN);
        User victim = newUser("r3_imp_all_victim", UserRole.USER);
        Device impersonation = impersonate(webLogin(admin), victim);
        Device victimOwnDevice = webLogin(victim);
        assertEquals(200, meWithCookie(impersonation.access()));

        logoutAllDevices(webLogin(admin));

        assertEquals(401, meWithCookie(impersonation.access()), "the impersonation access token dies with the admin's sign-out");
        assertEquals(200, meWithCookie(victimOwnDevice.access()), "the victim's own sign-in is not the admin's to end");
        // Last: presenting a revoked refresh token is reuse, which (by design, F01-8) ends every session of the row's user.
        assertEquals(401, refreshStatus(impersonation.refresh()), "and its refresh token mints nothing");
    }

    @Test
    void r3_adminPasswordChangeEndsTheImpersonationsTheyStarted() throws Exception {
        User admin = newUser("r3_imp_pw_admin", UserRole.ADMIN);
        User victim = newUser("r3_imp_pw_victim", UserRole.USER);
        Device impersonation = impersonate(webLogin(admin), victim);
        Device adminElsewhere = webLogin(admin);

        mockMvc.perform(post("/api/v1/users/me/password").with(csrf())
                        .cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, adminElsewhere.access()),
                                new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, adminElsewhere.refresh()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"NewPass@2026y\"}"))
                .andExpect(status().isOk());

        assertEquals(401, meWithCookie(impersonation.access()));
        assertEquals(401, refreshStatus(impersonation.refresh()));
    }

    /**
     * Impersonate replaces the browser's cookies, so the admin's own sign-in from before it is ended right there; revert then
     * starts the admin's sign-in again (same real login time). Before, that first sign-in outlived the admin's logout.
     */
    @Test
    void r3_impersonateEndsTheAdminsOwnSignIn_soNothingOfItOutlivesTheLaterLogout() throws Exception {
        User admin = newUser("r3_imp_orig_admin", UserRole.ADMIN);
        User victim = newUser("r3_imp_orig_victim", UserRole.USER);
        Device adminOriginal = webLogin(admin);
        Device impersonation = impersonate(adminOriginal, victim);

        // (Its refresh token is checked only at the end: presenting a revoked one is reuse, which ends every session.)
        assertEquals(401, meWithCookie(adminOriginal.access()), "the cookies the impersonation replaced are dead");

        Device adminAfterRevert = revert(impersonation);
        assertEquals(200, meWithCookie(adminAfterRevert.access()), "revert gives the admin a working sign-in back");

        webLogout(adminAfterRevert);

        assertEquals(401, meWithCookie(adminOriginal.access()));
        assertEquals(401, refreshStatus(adminOriginal.refresh()));
        assertEquals(401, meWithCookie(adminAfterRevert.access()));
    }

    /** H22, like change password: an impersonating admin must not sign the victim out of every real device. */
    @Test
    void r3_signOutEverywhereIsRefusedDuringImpersonation() throws Exception {
        User admin = newUser("r3_imp_block_admin", UserRole.ADMIN);
        User victim = newUser("r3_imp_block_victim", UserRole.USER);
        Device victimOwnDevice = webLogin(victim);
        Device impersonation = impersonate(webLogin(admin), victim);

        mockMvc.perform(post("/api/auth/logout-all-devices").with(csrf())
                        .cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, impersonation.access()),
                                new Cookie(CookieUtil.REFRESH_TOKEN_COOKIE, impersonation.refresh())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1252));

        assertEquals(200, meWithCookie(victimOwnDevice.access()), "the victim's real devices stay signed in");
        assertEquals(0, userRepository.findById(victim.getId()).orElseThrow().getSessionVersion());
        assertEquals(200, meWithCookie(impersonation.access()), "nothing was ended, not even the impersonation");
    }

    /**
     * A token without {@code sid} (minted before the deploy) is accepted for 15 minutes after its {@code iat}; a profile switch
     * used to re-sign it with a fresh {@code iat}, so switching every 14 minutes kept it alive forever. It is refused now
     * (1005, 401): the client refreshes, which mints a {@code sid} token, and retries.
     */
    @Test
    void r3_aTokenWithoutSidIsNotRenewedByAProfileSwitch() throws Exception {
        User user = newUser("r3_legacy_switch", UserRole.USER);
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(user.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Instant now = Instant.now();
        String legacy = signedToken(user, now.minus(Duration.ofMinutes(14)), now.plus(Duration.ofMinutes(1)), null);
        assertEquals(200, meWithCookie(legacy), "precondition: a 14-minute-old token without sid is still accepted");

        MvcResult switched = mockMvc.perform(post("/api/v1/profiles/select").with(csrf())
                        .cookie(new Cookie(CookieUtil.ACCESS_TOKEN_COOKIE, legacy))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profileId\":\"" + profile.getId() + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1005))
                .andReturn();
        assertNull(switched.getResponse().getCookie(CookieUtil.ACCESS_TOKEN_COOKIE), "no new token is minted from it");
    }

    private interface Call {
        void run() throws Exception;
    }

    private int count(Connection connection, String sql, String param) throws Exception {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /**
     * Runs {@code ending} while a refresh of {@code device}'s sign-in is in the middle of rotating it — driven deterministically,
     * the refresh's own statements on a JDBC connection: lock the presented row (FOR UPDATE, as AuthServiceImpl.refresh does
     * first), wait until {@code ending} waits on that lock, then revoke the row, insert the rotated row of the SAME sign-in and
     * commit. Returns the rotated row's raw refresh token.
     */
    private String endWhileARefreshRotates(User user, Device device, Call ending) throws Exception {
        String family = jwtUtil.extractSessionId(device.access());
        assertNotNull(family);
        String rotatedRaw = "r3-rotated-" + UUID.randomUUID();
        try (Connection refreshTx = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Connection probe = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
            refreshTx.setAutoCommit(false);
            String rowId;
            try (PreparedStatement ps = refreshTx.prepareStatement(
                    "SELECT id FROM \"Session\" WHERE \"refreshTokenHash\" = ? AND \"revokedAt\" IS NULL FOR UPDATE")) {
                ps.setString(1, jwtUtil.hashToken(device.refresh()));
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    rowId = rs.getString(1);
                }
            }

            CompletableFuture<Void> ended = CompletableFuture.runAsync(() -> {
                try {
                    ending.run();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });

            boolean blocked = false;
            for (int i = 0; i < 100 && !blocked; i++) {
                try (PreparedStatement ps = probe.prepareStatement(
                        "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE '%Session%'");
                     ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    blocked = rs.getInt(1) > 0;
                }
                if (!blocked) {
                    Thread.sleep(100);
                }
            }
            assertTrue(blocked, "precondition: the logout waits on the row lock the refresh holds");

            try (PreparedStatement ps = refreshTx.prepareStatement("UPDATE \"Session\" SET \"revokedAt\" = now() WHERE id = ?")) {
                ps.setString(1, rowId);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = refreshTx.prepareStatement(
                    "INSERT INTO \"Session\" (id, \"userId\", \"refreshTokenHash\", \"clientType\", \"createdAt\", \"expiresAt\","
                            + " \"familyId\", \"authenticatedAt\", \"absoluteExpiresAt\")"
                            + " VALUES (?, ?, ?, 'WEB', now(), now() + interval '7 days', ?, now(), now() + interval '30 days')")) {
                ps.setString(1, UUID.randomUUID().toString());
                ps.setString(2, user.getId());
                ps.setString(3, jwtUtil.hashToken(rotatedRaw));
                ps.setString(4, family);
                ps.executeUpdate();
            }
            refreshTx.commit();
            ended.get(30, TimeUnit.SECONDS);
        }
        return rotatedRaw;
    }

    /**
     * Logout racing a refresh of the same sign-in: logout's UPDATE waits for the row the refresh holds, then skips it (revoked by
     * now) and cannot see the rotated row the refresh inserted — the sign-in kept one live row, and the access token that refresh
     * issued kept working after logout.
     */
    @Test
    void r3_logoutRacingARefreshOfTheSameSignInLeavesNoLiveRow() throws Exception {
        User user = newUser("r3_logout_race", UserRole.USER);
        Device device = webLogin(user);
        String family = jwtUtil.extractSessionId(device.access());

        String rotated = endWhileARefreshRotates(user, device, () -> webLogout(device));

        try (Connection probe = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
            assertEquals(0, count(probe, "SELECT count(*) FROM \"Session\" WHERE \"familyId\" = ? AND \"revokedAt\" IS NULL", family),
                    "logout ends the sign-in even when a refresh of it commits meanwhile");
        }
        assertEquals(401, meWithCookie(device.access()), "the sign-in's access tokens are refused");
        assertEquals(401, refreshStatus(rotated), "and the rotated refresh token mints nothing");
    }

    /**
     * The same race against "sign out everywhere" (and, through the same code, password change/reset and refresh-reuse
     * handling): the rotated row of another device's sign-in survived, and although the access token that refresh issued
     * carries the old sessionVersion, its refresh token minted a working session after the sign-out.
     */
    @Test
    void r3_signOutEverywhereRacingARefreshOnAnotherDeviceLeavesNoLiveRow() throws Exception {
        User user = newUser("r3_all_race", UserRole.USER);
        Device laptop = webLogin(user);
        Device phone = webLogin(user);

        String rotated = endWhileARefreshRotates(user, phone, () -> logoutAllDevices(laptop));

        try (Connection probe = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
            assertEquals(0, count(probe, "SELECT count(*) FROM \"Session\" WHERE \"userId\" = ? AND \"revokedAt\" IS NULL", user.getId()),
                    "sign out everywhere leaves no live session, even one rotated meanwhile");
        }
        assertEquals(401, refreshStatus(rotated), "the phone's rotated refresh token mints nothing");
    }
}
