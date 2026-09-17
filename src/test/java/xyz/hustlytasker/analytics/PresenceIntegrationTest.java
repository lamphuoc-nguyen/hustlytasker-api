package xyz.hustlytasker.analytics;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.analytics.entity.AnalyticsSession;
import xyz.hustlytasker.analytics.entity.UserPresence;
import xyz.hustlytasker.analytics.repository.AnalyticsSessionRepository;
import xyz.hustlytasker.analytics.repository.UserPresenceRepository;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.UUID;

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
 * P4 Giai đoạn B — {@code POST /api/v1/presence/heartbeat} (B4–B6) và
 * {@code GET /api/v1/presence/live} (B7–B9).
 *
 * <h2>Vì sao là test tích hợp chứ không Mockito</h2>
 * Ba mệnh đề mà giai đoạn này phải chứng minh đều nằm ở <b>biên giới HTTP</b>, không ở method:
 * <ul>
 *   <li>"không có tham số nào để ghi hiện diện thay người khác" ({@code B4}, msg#5) — gọi thẳng
 *       {@code presenceService.heartbeat(idCuaB, ...)} sẽ ghi được cho B ngay, và một unit test như
 *       thế "chứng minh" điều ngược lại với sự thật. Cùng bài học {@code F01-12}/{@code P8}.</li>
 *   <li>Trục tenant đến từ <b>claim {@code activeProfileId} trong JWT</b> — chỉ tồn tại khi có
 *       filter thật chạy.</li>
 *   <li>Trần rate limit đi qua Redis thật.</li>
 * </ul>
 *
 * <h2>Đây là lá chắn THAY THẾ, không phải test bổ sung ({@code B2}/{@code P4-4})</h2>
 * {@code UserPresence} không có cột tenant nào nên {@code WorkspaceScopedRepositoryTest} <b>không
 * soi</b> {@code UserPresenceRepository}. Ba test IDOR dưới đây ({@code live_*}) là thứ duy nhất
 * đứng thay nó — cùng cách P8 làm cho {@code TaskTag}. Xoá chúng là mở lại đúng lỗ đó.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PresenceIntegrationTest {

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

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private UserPresenceRepository userPresenceRepository;
    @Autowired private AnalyticsSessionRepository analyticsSessionRepository;

    private Profile newProfile(String prefix) {
        return profileRepository.save(Profile.builder()
                .name(prefix + "_" + UUID.randomUUID())
                .build());
    }

    private User newUser(String prefix, String profileId, UserRole role) {
        return userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(role)
                .profileId(profileId)
                .sessionVersion(0)
                .build());
    }

    /** Token KHÔNG kèm claim {@code activeProfileId} — người dùng chưa chọn profile. */
    private String bearerNoProfile(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    /**
     * Token mang claim {@code activeProfileId} — dựng giống {@code ProfileServiceImpl.selectProfile}: claim chỉ được phát
     * cho người CÓ {@code ProfileAccess}. OC A2 (OPEN_ITEMS N47-1) làm {@code AnalyticsCallerGuard} fail closed khi thiếu
     * hàng đó, nên fixture phải có nó (role USER) — trừ khi test đã tự đặt một role (vd. CLIENT) trước khi gọi.
     */
    private String bearerFor(User user, String activeProfileId) {
        if (!profileAccessRepository.existsByUserIdAndProfileId(user.getId(), activeProfileId)) {
            profileAccessRepository.save(ProfileAccess.builder()
                    .userId(user.getId()).profileId(activeProfileId).role(ProfileRole.USER).build());
        }
        return "Bearer " + jwtUtil.generateAccessToken(
                user.getId(), user.getRole().name(), user.getSessionVersion(), activeProfileId);
    }

    private void seedPresence(String userId, String status, LocalDateTime lastHeartbeat) {
        userPresenceRepository.save(UserPresence.builder()
                .userId(userId).status(status).lastHeartbeat(lastHeartbeat).build());
    }

    // ────────────────────────────────────────────────── B4 · ghi nhịp tim

    @Test
    void heartbeat_createsRowThenUpdatesSameRow() throws Exception {
        Profile profile = newProfile("b4");
        User user = newUser("b4", profile.getId(), UserRole.USER);

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ONLINE\"}"))
                .andExpect(status().isOk());

        UserPresence afterFirst = userPresenceRepository.findById(user.getId()).orElseThrow();
        assertEquals("ONLINE", afterFirst.getStatus());
        LocalDateTime firstBeat = afterFirst.getLastHeartbeat();

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"AWAY\"}"))
                .andExpect(status().isOk());

        // Khoá chính là userId ⇒ lần hai là UPDATE, không phải hàng thứ hai (upsert của hệ cũ).
        assertEquals(1, userPresenceRepository.findAll().stream()
                .filter(p -> p.getUserId().equals(user.getId())).count());
        UserPresence afterSecond = userPresenceRepository.findById(user.getId()).orElseThrow();
        assertEquals("AWAY", afterSecond.getStatus());
        assertTrue(!afterSecond.getLastHeartbeat().isBefore(firstBeat));
    }

    /**
     * {@code B4} — msg#5 <i>"bỏ qua arg client"</i>, ghim ở đúng tầng mà nó có nghĩa.
     *
     * <p>Thân request mang thêm {@code userId} của một người khác. Kết quả phải là: hàng của NGƯỜI
     * GỌI được ghi, hàng của nạn nhân <b>không tồn tại</b>. Đây chính là lỗ
     * {@code AUDIT R1 — HIGH fix #16} của hệ cũ, được ghim lại để không ai "tiện tay" thêm trường
     * {@code userId} vào DTO sau này.
     */
    @Test
    void heartbeat_ignoresUserIdSuppliedInBody() throws Exception {
        Profile profile = newProfile("b4_idor");
        User caller = newUser("b4_caller", profile.getId(), UserRole.USER);
        User victim = newUser("b4_victim", profile.getId(), UserRole.USER);

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(caller, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ONLINE\",\"userId\":\"" + victim.getId() + "\"}"))
                .andExpect(status().isOk());

        assertTrue(userPresenceRepository.findById(caller.getId()).isPresent());
        assertTrue(userPresenceRepository.findById(victim.getId()).isEmpty());
    }

    // ────────────────────────────────────────────────── B5 · hai dead state

    @Test
    void heartbeat_rejectsBusy_asDeadState() throws Exception {
        Profile profile = newProfile("b5_busy");
        User user = newUser("b5_busy", profile.getId(), UserRole.USER);

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"BUSY\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1244));

        assertTrue(userPresenceRepository.findById(user.getId()).isEmpty());
    }

    @Test
    void heartbeat_rejectsOffline_asDeadState() throws Exception {
        Profile profile = newProfile("b5_off");
        User user = newUser("b5_off", profile.getId(), UserRole.USER);

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"OFFLINE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1244));
    }

    @Test
    void heartbeat_rejectsUnknownStatusString() throws Exception {
        Profile profile = newProfile("b5_junk");
        User user = newUser("b5_junk", profile.getId(), UserRole.USER);

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"SLEEPING\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1244));
    }

    // ────────────────────────────────────────────────── B6 · trần

    @Test
    void heartbeat_isRateLimitedPerUser() throws Exception {
        Profile profile = newProfile("b6");
        User user = newUser("b6", profile.getId(), UserRole.USER);
        String token = bearerFor(user, profile.getId());

        // Trần là 30/phút/user; lượt thứ 31 trong cùng cửa sổ phải bị chặn.
        for (int i = 0; i < 30; i++) {
            mockMvc.perform(post("/api/v1/presence/heartbeat")
                            .with(csrf()).header("Authorization", token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"status\":\"ONLINE\"}"))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ONLINE\"}"))
                .andExpect(status().isTooManyRequests());
    }

    // ────────────────────────────────────────────────── B7 · bảng đang online

    @Test
    void live_returnsOwnProfileMembers_newestFirst_withNicknameFallback() throws Exception {
        Profile profile = newProfile("b7");
        User caller = newUser("b7_caller", profile.getId(), UserRole.ADMIN);
        User older = newUser("b7_older", profile.getId(), UserRole.USER);
        User newer = newUser("b7_newer", profile.getId(), UserRole.USER);
        newer.setNickname("Biệt danh");
        userRepository.save(newer);

        LocalDateTime now = LocalDateTime.now();
        seedPresence(older.getId(), "AWAY", now.minusMinutes(3));
        seedPresence(newer.getId(), "ONLINE", now.minusSeconds(10));

        mockMvc.perform(get("/api/v1/presence/live")
                        .header("Authorization", bearerFor(caller, profile.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                // lastHeartbeat DESC — người vừa hoạt động lên đầu
                .andExpect(jsonPath("$.data[0].userId").value(newer.getId()))
                .andExpect(jsonPath("$.data[0].status").value("ONLINE"))
                // nickname → username → "Unknown"
                .andExpect(jsonPath("$.data[0].username").value("Biệt danh"))
                .andExpect(jsonPath("$.data[1].userId").value(older.getId()))
                .andExpect(jsonPath("$.data[1].username").value(older.getUsername()));
    }

    /**
     * {@code B9} — IDOR. Lá chắn tự động không che bảng này ({@code P4-4}); test này là lá chắn.
     */
    @Test
    void live_neverLeaksPresenceOfAnotherProfile() throws Exception {
        Profile mine = newProfile("b9_mine");
        Profile theirs = newProfile("b9_theirs");
        User caller = newUser("b9_caller", mine.getId(), UserRole.ADMIN);
        User stranger = newUser("b9_stranger", theirs.getId(), UserRole.USER);

        seedPresence(stranger.getId(), "ONLINE", LocalDateTime.now());

        mockMvc.perform(get("/api/v1/presence/live")
                        .header("Authorization", bearerFor(caller, mine.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        // Và cũng không đọc được bằng cách tự khai profile của người ta trong token: claim
        // activeProfileId chỉ do máy chủ phát hành khi người dùng CHỌN profile họ có quyền.
        // (Ghim ở đây để lần sau ai định nhận profileId từ path/query thì thấy test này.)
        assertTrue(userPresenceRepository.findById(stranger.getId()).isPresent());
    }

    /**
     * {@code D7} vế 1 — {@code User.role = CLIENT}. Trước OC B6 là "200 + mảng rỗng" (guard); từ OC B6 (Q-OC-6 = b) CLIENT toàn cục
     * bị {@code JwtAuthenticationFilter} từ chối trước khi tới guard ⇒ 401. Vế ProfileAccess.role = CLIENT (test ngay dưới) vẫn là mảng rỗng.
     */
    @Test
    void live_isUnauthorizedForGlobalClientAccount() throws Exception {
        Profile profile = newProfile("d7_global");
        User client = newUser("d7_client", profile.getId(), UserRole.CLIENT);
        User staff = newUser("d7_staff", profile.getId(), UserRole.USER);
        seedPresence(staff.getId(), "ONLINE", LocalDateTime.now());

        mockMvc.perform(get("/api/v1/presence/live")
                        .header("Authorization", bearerFor(client, profile.getId())))
                .andExpect(status().isUnauthorized());
    }

    /**
     * {@code D7} vế 2 — {@code ProfileAccess.role = CLIENT} ⇒ mảng rỗng, DÙ tài khoản là
     * {@code USER} ở cấp hệ thống. Đây là vế mà một bản port đọc lướt sẽ bỏ mất.
     */
    @Test
    void live_returnsEmptyWhenProfileRoleIsClient() throws Exception {
        Profile profile = newProfile("d7_profile");
        User user = newUser("d7_profile_user", profile.getId(), UserRole.USER);
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(user.getId()).profileId(profile.getId()).role(ProfileRole.CLIENT).build());
        User staff = newUser("d7_profile_staff", profile.getId(), UserRole.USER);
        seedPresence(staff.getId(), "ONLINE", LocalDateTime.now());

        mockMvc.perform(get("/api/v1/presence/live")
                        .header("Authorization", bearerFor(user, profile.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    /**
     * OC A2 (OPEN_ITEMS N47-1) — claim {@code activeProfileId} chỉ được phát khi còn {@code ProfileAccess}
     * ({@code ProfileServiceImpl.selectProfile}), nhưng access token sống 15 phút. Người vừa bị thu hồi quyền vẫn cầm
     * token cũ ⇒ guard phải fail closed khi không còn {@code ProfileAccess}, cùng hành vi "mảng rỗng" với khách.
     */
    @Test
    void live_returnsEmptyOnceTheCallersProfileAccessIsRevoked_evenWithAStillValidToken() throws Exception {
        Profile profile = newProfile("oc_a2");
        User member = newUser("oc_a2_member", profile.getId(), UserRole.USER);
        ProfileAccess access = profileAccessRepository.save(ProfileAccess.builder()
                .userId(member.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());
        User staff = newUser("oc_a2_staff", profile.getId(), UserRole.USER);
        seedPresence(staff.getId(), "ONLINE", LocalDateTime.now());
        String tokenIssuedWhileAMember = bearerFor(member, profile.getId());

        mockMvc.perform(get("/api/v1/presence/live").header("Authorization", tokenIssuedWhileAMember))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        profileAccessRepository.delete(access);

        mockMvc.perform(get("/api/v1/presence/live").header("Authorization", tokenIssuedWhileAMember))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    /** msg#25 — chưa chọn profile ⇒ mảng rỗng, KHÔNG phải lỗi. */
    @Test
    void live_returnsEmptyWhenNoActiveProfileClaim() throws Exception {
        Profile profile = newProfile("b7_noclaim");
        User caller = newUser("b7_noclaim", profile.getId(), UserRole.ADMIN);
        seedPresence(caller.getId(), "ONLINE", LocalDateTime.now());

        mockMvc.perform(get("/api/v1/presence/live")
                        .header("Authorization", bearerNoProfile(caller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ────────────────────────────────────────────────── B8 · cửa sổ 5 phút

    /**
     * {@code B8} — hàng quá 5 phút bị <b>lọc khỏi danh sách</b>, nhưng {@code status} trong DB
     * <b>KHÔNG đổi</b>. Vế thứ hai của assert là phần quan trọng: nó ghim rằng không ai "sửa cho hợp
     * lý" bằng một cron chuyển trạng thái về {@code OFFLINE}. Diagram nói rõ là không có bước đó.
     */
    @Test
    void live_filtersOutStaleRows_butDoesNotChangeTheirStatus() throws Exception {
        Profile profile = newProfile("b8");
        User caller = newUser("b8_caller", profile.getId(), UserRole.ADMIN);
        User stale = newUser("b8_stale", profile.getId(), UserRole.USER);
        User fresh = newUser("b8_fresh", profile.getId(), UserRole.USER);

        LocalDateTime now = LocalDateTime.now();
        seedPresence(stale.getId(), "ONLINE", now.minusMinutes(6));
        seedPresence(fresh.getId(), "ONLINE", now.minusMinutes(4));

        mockMvc.perform(get("/api/v1/presence/live")
                        .header("Authorization", bearerFor(caller, profile.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].userId").value(fresh.getId()));

        assertEquals("ONLINE", userPresenceRepository.findById(stale.getId()).orElseThrow().getStatus());
    }

    // ──────────────────────────────────────── G3 · phiên phân tích (nhánh opt của msg#8)

    /**
     * {@code G3} — msg#8 là một {@code opt}: <b>không</b> có {@code trackingSessionId} thì không có
     * phiên phân tích nào được tạo, và nhịp tim vẫn ghi bình thường.
     *
     * <p>Ghim vế thứ hai ({@code noneMatch}) là phần có giá trị: một bản sửa "cho tiện" sinh id ở
     * server khi client không gửi sẽ làm mỗi lượt nhịp tim đẻ một hàng mới — 2 hàng/phút/tab, mãi mãi.
     */
    @Test
    void heartbeat_withoutTrackingSessionId_writesNoAnalyticsSession() throws Exception {
        Profile profile = newProfile("g3_none");
        User user = newUser("g3_none", profile.getId(), UserRole.USER);

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ONLINE\"}"))
                .andExpect(status().isOk());

        assertTrue(userPresenceRepository.findById(user.getId()).isPresent());
        assertTrue(analyticsSessionRepository.findAll().stream()
                .noneMatch(a -> user.getId().equals(a.getUserId())));
    }

    /**
     * {@code G3} — {@code session.upsert}: nhịp thứ hai cùng id phải <b>cập nhật</b> hàng cũ, không
     * đẻ hàng thứ hai. {@code startTime} giữ nguyên (mốc bắt đầu lượt duyệt), {@code endTime} tiến
     * lên, {@code durationSec} được điền — cột mà hệ cũ để {@code NULL} ở mọi hàng.
     */
    @Test
    void heartbeat_withTrackingSessionId_upsertsSameRowAndKeepsStartTime() throws Exception {
        Profile profile = newProfile("g3_upsert");
        User user = newUser("g3_upsert", profile.getId(), UserRole.USER);
        String trackingId = UUID.randomUUID().toString();

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("User-Agent", "JUnit/1.0")
                        .content("{\"status\":\"ONLINE\",\"trackingSessionId\":\"" + trackingId + "\"}"))
                .andExpect(status().isOk());

        AnalyticsSession first = analyticsSessionRepository.findById(trackingId).orElseThrow();
        assertEquals(user.getId(), first.getUserId());
        assertEquals(profile.getId(), first.getProfileId());
        assertEquals("JUnit/1.0", first.getUserAgent());
        assertNotNull(first.getIpAddress());
        assertNotNull(first.getEndTime());
        assertNotNull(first.getDurationSec());
        LocalDateTime startTime = first.getStartTime();

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"AWAY\",\"trackingSessionId\":\"" + trackingId + "\"}"))
                .andExpect(status().isOk());

        assertEquals(1, analyticsSessionRepository.findAll().stream()
                .filter(a -> a.getId().equals(trackingId)).count());
        AnalyticsSession second = analyticsSessionRepository.findById(trackingId).orElseThrow();
        assertEquals(startTime, second.getStartTime());
        assertTrue(!second.getEndTime().isBefore(first.getEndTime()));
    }

    /**
     * {@code G3} / {@code P4-27} — <b>lỗ hổng duy nhất việc tách bảng không tự đóng.</b>
     *
     * <p>Khoá chính do client cấp, nên bắt được id của người khác là ghi đè được hàng của họ. Hệ cũ
     * {@code upsert where { id: trackingId }} không kiểm chủ sở hữu; bản port ném 1247 và hàng của
     * nạn nhân phải <b>còn nguyên từng trường</b> — không chỉ "không tạo hàng mới".
     */
    @Test
    void heartbeat_rejectsTrackingSessionOwnedByAnotherUser() throws Exception {
        Profile profile = newProfile("g3_idor");
        User victim = newUser("g3_victim", profile.getId(), UserRole.USER);
        User attacker = newUser("g3_attacker", profile.getId(), UserRole.USER);
        String trackingId = UUID.randomUUID().toString();

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(victim, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("User-Agent", "victim-browser")
                        .content("{\"status\":\"ONLINE\",\"trackingSessionId\":\"" + trackingId + "\"}"))
                .andExpect(status().isOk());
        AnalyticsSession before = analyticsSessionRepository.findById(trackingId).orElseThrow();

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(attacker, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("User-Agent", "attacker-browser")
                        .content("{\"status\":\"ONLINE\",\"trackingSessionId\":\"" + trackingId + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1247));

        AnalyticsSession after = analyticsSessionRepository.findById(trackingId).orElseThrow();
        assertEquals(victim.getId(), after.getUserId());
        assertEquals("victim-browser", after.getUserAgent());
        assertEquals(before.getEndTime(), after.getEndTime());
    }

    /**
     * {@code G3} — hàng <b>vô chủ</b> ({@code userId IS NULL}) cũng không nhặt được.
     *
     * <p>Hàng như thế có thật: hàng di trú từ {@code "Session"} có thể mang {@code userId} rỗng, và
     * FK {@code ON DELETE SET NULL} sinh ra chúng mỗi khi một tài khoản bị xoá. Cho phép "nhận nuôi"
     * một id vô chủ là đúng lỗ của {@code P4-27}, chỉ chậm hơn một nhịp.
     */
    @Test
    void heartbeat_rejectsOwnerlessTrackingSession() throws Exception {
        Profile profile = newProfile("g3_orphan");
        User user = newUser("g3_orphan", profile.getId(), UserRole.USER);
        String trackingId = UUID.randomUUID().toString();
        analyticsSessionRepository.save(AnalyticsSession.builder()
                .id(trackingId).userId(null).startTime(LocalDateTime.now()).build());

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ONLINE\",\"trackingSessionId\":\"" + trackingId + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1247));

        assertNull(analyticsSessionRepository.findById(trackingId).orElseThrow().getUserId());
    }

    /**
     * {@code G3} — khoá chính là {@code text} nên tầng DB không chặn gì; {@code @Pattern} UUID trên
     * DTO là ràng buộc DUY NHẤT giữ khoá ở đúng hình dạng hệ cũ sinh ra.
     */
    @Test
    void heartbeat_rejectsNonUuidTrackingSessionId() throws Exception {
        Profile profile = newProfile("g3_badid");
        User user = newUser("g3_badid", profile.getId(), UserRole.USER);

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ONLINE\",\"trackingSessionId\":\"not-a-uuid\"}"))
                .andExpect(status().isBadRequest());

        assertTrue(analyticsSessionRepository.findById("not-a-uuid").isEmpty());
    }

    /**
     * {@code G3} — chưa chọn profile thì hàng phiên vẫn được ghi với {@code profileId = null}, và
     * hàng đó <b>fail closed</b>: nó không thuộc về profile nào cả.
     *
     * <p>Vế "vẫn ghi" là hành vi của Giai đoạn B (nhịp tim không đòi profile); vế "null" là thứ làm
     * cho mọi đường đọc của Giai đoạn F không bao giờ nhìn thấy nó. Ghim cả hai cạnh nhau để lượt sau
     * không "sửa" thành một giá trị mặc định.
     */
    @Test
    void heartbeat_withoutActiveProfile_writesSessionWithNullProfileId() throws Exception {
        Profile profile = newProfile("g3_noprofile");
        User user = newUser("g3_noprofile", profile.getId(), UserRole.USER);
        String trackingId = UUID.randomUUID().toString();

        mockMvc.perform(post("/api/v1/presence/heartbeat")
                        .with(csrf()).header("Authorization", bearerNoProfile(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ONLINE\",\"trackingSessionId\":\"" + trackingId + "\"}"))
                .andExpect(status().isOk());

        assertNull(analyticsSessionRepository.findById(trackingId).orElseThrow().getProfileId());
    }
}
