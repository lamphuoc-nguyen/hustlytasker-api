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
import xyz.hustlytasker.analytics.entity.Event;
import xyz.hustlytasker.analytics.repository.AnalyticsSessionRepository;
import xyz.hustlytasker.analytics.repository.EventRepository;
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
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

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
 * P4 Giai đoạn F — {@code POST /api/v1/analytics/events} ({@code F1}/{@code F3}/{@code F4}) và ba
 * đường đọc {@code F5} ({@code /session-trends}, {@code /event-logs}, {@code /friction}).
 *
 * <h2>Vì sao là test tích hợp, và vì sao là lớp RIÊNG</h2>
 * Ba mệnh đề của giai đoạn này chỉ có nghĩa ở biên giới HTTP: trục tenant đến từ <b>claim
 * {@code activeProfileId} trong JWT</b> (gọi thẳng service sẽ "chứng minh" điều ngược với sự thật),
 * trần rate limit đi qua Redis thật, và ràng buộc kích thước lô đi qua Bean Validation của
 * controller. Lớp riêng chứ không nối vào {@code PresenceIntegrationTest} vì fixture khác hẳn: ở đây
 * mọi test đều cần một hàng {@code AnalyticsSession} và phần lớn cần {@code Event}.
 *
 * <h2>⚠️ Đây là lá chắn tenant THAY THẾ cho hai bảng ({@code P4-4} / {@code N16})</h2>
 * Cả {@code Event} lẫn {@code AnalyticsSession} đều <b>không</b> implement
 * {@code WorkspaceScopedEntity} (không có {@code workspaceId}), nên
 * {@code WorkspaceScopedRepositoryTest} không soi hai repository của chúng. Ba test
 * {@code *_neverLeaksAnotherProfile*} dưới đây là thứ duy nhất đứng thay nó. Xoá chúng là mở lại
 * đúng lỗ đó.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TrackingIntegrationTest {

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
    @Autowired private AnalyticsSessionRepository analyticsSessionRepository;
    @Autowired private EventRepository eventRepository;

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

    private String bearerNoProfile(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(
                user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    /** Một phiên phân tích như Giai đoạn G tạo ra: id do client cấp, có chủ, gắn vào một profile. */
    private AnalyticsSession seedSession(String userId, String profileId, LocalDateTime startTime) {
        return analyticsSessionRepository.save(AnalyticsSession.builder()
                .id(UUID.randomUUID().toString())
                .userId(userId)
                .profileId(profileId)
                .startTime(startTime)
                .endTime(startTime)
                .build());
    }

    private Event seedEvent(String sessionId, String userId, String type, String feature,
                            LocalDateTime at) {
        return eventRepository.save(Event.builder()
                .sessionId(sessionId).userId(userId)
                .eventType(type).featureName(feature).createdAt(at)
                .build());
    }

    private String batchOf(String sessionId, String... types) {
        String events = java.util.Arrays.stream(types)
                .map(t -> "{\"eventType\":\"" + t + "\",\"featureName\":\"/x\"}")
                .collect(Collectors.joining(","));
        return "{\"trackingSessionId\":\"" + sessionId + "\",\"events\":[" + events + "]}";
    }

    // ───────────────────────────────────────────── F1 · ghi lô sự kiện

    /**
     * {@code F1} — {@code Q-P4-3} = (a): một request, cả lô. Server điền
     * {@code userId}/{@code sessionId}/{@code createdAt}; client chỉ nói loại và bối cảnh.
     */
    @Test
    void trackEvents_writesWholeBatch_andStampsCallerAndSession() throws Exception {
        Profile profile = newProfile("f1");
        User user = newUser("f1", profile.getId(), UserRole.USER);
        AnalyticsSession session = seedSession(user.getId(), profile.getId(), LocalDateTime.now());

        mockMvc.perform(post("/api/v1/analytics/events")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batchOf(session.getId(), "PAGE_VIEW", "BUTTON_CLICK", "REVISION")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(3));

        List<Event> written = eventRepository.findAll().stream()
                .filter(e -> session.getId().equals(e.getSessionId())).toList();
        assertEquals(3, written.size());
        for (Event e : written) {
            // ⚠️ userId LUÔN được điền, khác hệ cũ — nơi 14/14 hàng có userId NULL vì `trackEvent`
            // không có cổng xác thực nào (`P4-28`).
            assertEquals(user.getId(), e.getUserId());
            assertNotNull(e.getCreatedAt());
            // metadata vắng mặt ⇒ SQL NULL, KHÔNG phải JSON scalar `null` (`P4-29`).
            assertNull(e.getMetadata());
        }
    }

    /**
     * {@code F1} — phiên không tồn tại ⇒ 1248, KHÔNG phải 500 từ ràng buộc khoá ngoại, và KHÔNG phải
     * "tự tạo phiên hộ" (một đường ghi thứ hai vào {@code AnalyticsSession} là chỗ thứ hai phải kiểm
     * quyền sở hữu).
     */
    @Test
    void trackEvents_rejectsUnknownSession() throws Exception {
        Profile profile = newProfile("f1_nosession");
        User user = newUser("f1_nosession", profile.getId(), UserRole.USER);
        String ghost = UUID.randomUUID().toString();

        mockMvc.perform(post("/api/v1/analytics/events")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batchOf(ghost, "PAGE_VIEW")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1248));

        assertTrue(analyticsSessionRepository.findById(ghost).isEmpty());
    }

    /**
     * {@code F1} / {@code P4-27} — <b>chỗ nguy hiểm hơn của cùng một lỗ.</b> Ghi đè {@code endTime}
     * của người khác đã tệ; gắn sự kiện của mình vào phiên của họ làm hỏng chính dữ liệu mà cụm này
     * tồn tại để phân tích, và làm hỏng nó theo cách không ai nhìn ra sau vài tuần.
     */
    @Test
    void trackEvents_rejectsSessionOwnedByAnotherUser() throws Exception {
        Profile profile = newProfile("f1_idor");
        User victim = newUser("f1_victim", profile.getId(), UserRole.USER);
        User attacker = newUser("f1_attacker", profile.getId(), UserRole.USER);
        AnalyticsSession session = seedSession(victim.getId(), profile.getId(), LocalDateTime.now());

        mockMvc.perform(post("/api/v1/analytics/events")
                        .with(csrf()).header("Authorization", bearerFor(attacker, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batchOf(session.getId(), "PAGE_VIEW")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1247));

        assertTrue(eventRepository.findAll().stream()
                .noneMatch(e -> session.getId().equals(e.getSessionId())));
    }

    /** {@code F1} — lô rỗng là một request vô nghĩa; từ chối ở tầng validation, không ghi gì. */
    @Test
    void trackEvents_rejectsEmptyBatch() throws Exception {
        Profile profile = newProfile("f1_empty");
        User user = newUser("f1_empty", profile.getId(), UserRole.USER);
        AnalyticsSession session = seedSession(user.getId(), profile.getId(), LocalDateTime.now());

        mockMvc.perform(post("/api/v1/analytics/events")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"trackingSessionId\":\"" + session.getId() + "\",\"events\":[]}"))
                .andExpect(status().isBadRequest());
    }

    /**
     * {@code F1} — trần 50/lô. Đây là trần <b>thứ nhất</b>; trần thứ hai (số sự kiện mỗi phút) nằm ở
     * {@code RateLimitService}. Thiếu trần này thì một request hợp lệ là một lượt {@code INSERT}
     * không giới hạn.
     */
    @Test
    void trackEvents_rejectsBatchOverFifty() throws Exception {
        Profile profile = newProfile("f1_big");
        User user = newUser("f1_big", profile.getId(), UserRole.USER);
        AnalyticsSession session = seedSession(user.getId(), profile.getId(), LocalDateTime.now());
        String[] fiftyOne = IntStream.range(0, 51).mapToObj(i -> "PAGE_VIEW").toArray(String[]::new);

        mockMvc.perform(post("/api/v1/analytics/events")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batchOf(session.getId(), fiftyOne)))
                .andExpect(status().isBadRequest());

        assertTrue(eventRepository.findAll().stream()
                .noneMatch(e -> session.getId().equals(e.getSessionId())));
    }

    /**
     * {@code F3} — {@code metadata} ghi xuống là một <b>object</b> jsonb đọc lại được, và một sự kiện
     * không có metadata để lại SQL {@code NULL}.
     *
     * <p>Ghim cả hai vế cạnh nhau vì {@code P4-29}: 100% hàng {@code Event} hiện có trên Neon mang
     * JSON scalar {@code null} — thứ làm {@code jsonb_object_keys} ném lỗi và làm mọi phép
     * {@code metadata IS NOT NULL} nói dối. Đường ghi của bản port không được sinh thêm hàng như thế.
     */
    @Test
    void trackEvents_storesMetadataAsObject_andNullWhenAbsent() throws Exception {
        Profile profile = newProfile("f3");
        User user = newUser("f3", profile.getId(), UserRole.USER);
        AnalyticsSession session = seedSession(user.getId(), profile.getId(), LocalDateTime.now());

        String body = "{\"trackingSessionId\":\"" + session.getId() + "\",\"events\":["
                + "{\"eventType\":\"WITH_META\",\"featureName\":\"/a\",\"metadata\":{\"k\":\"v\"}},"
                + "{\"eventType\":\"NO_META\",\"featureName\":\"/b\"}]}";

        mockMvc.perform(post("/api/v1/analytics/events")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());

        List<Event> written = eventRepository.findAll().stream()
                .filter(e -> session.getId().equals(e.getSessionId())).toList();
        Event withMeta = written.stream().filter(e -> "WITH_META".equals(e.getEventType())).findFirst().orElseThrow();
        Event noMeta = written.stream().filter(e -> "NO_META".equals(e.getEventType())).findFirst().orElseThrow();

        assertTrue(withMeta.getMetadata().contains("\"k\""));
        assertTrue(withMeta.getMetadata().contains("\"v\""));
        assertNull(noMeta.getMetadata());
    }

    /** {@code F3} — trần 4 KB cho một cột {@code jsonb} do client khai tự do. */
    @Test
    void trackEvents_rejectsOversizedMetadata() throws Exception {
        Profile profile = newProfile("f3_big");
        User user = newUser("f3_big", profile.getId(), UserRole.USER);
        AnalyticsSession session = seedSession(user.getId(), profile.getId(), LocalDateTime.now());
        String huge = "x".repeat(5000);

        String body = "{\"trackingSessionId\":\"" + session.getId() + "\",\"events\":["
                + "{\"eventType\":\"BIG\",\"featureName\":\"/a\",\"metadata\":{\"blob\":\"" + huge + "\"}}]}";

        mockMvc.perform(post("/api/v1/analytics/events")
                        .with(csrf()).header("Authorization", bearerFor(user, profile.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1249));

        assertTrue(eventRepository.findAll().stream()
                .noneMatch(e -> session.getId().equals(e.getSessionId())));
    }

    // ───────────────────────────────────────────── F5 · biểu đồ phiên

    /**
     * {@code F5} — đúng 24 cột, kể cả những giờ không có phiên nào.
     *
     * <p>Vế "kể cả giờ rỗng" là phần đáng ghim: gom theo dữ liệu có sẵn sẽ làm một giờ trống
     * <b>biến mất khỏi trục hoành</b> thay vì hiện thành cột 0, và biểu đồ đổi hình dạng theo dữ liệu
     * thay vì theo thời gian.
     */
    @Test
    void sessionTrends_returnsExactly24Buckets_countingOnlyOwnProfile() throws Exception {
        Profile mine = newProfile("f5_trend_mine");
        Profile theirs = newProfile("f5_trend_theirs");
        User caller = newUser("f5_trend_caller", mine.getId(), UserRole.ADMIN);
        User stranger = newUser("f5_trend_stranger", theirs.getId(), UserRole.USER);

        LocalDateTime twoHoursAgo = LocalDateTime.now().minusHours(2);
        seedSession(caller.getId(), mine.getId(), twoHoursAgo);
        seedSession(caller.getId(), mine.getId(), twoHoursAgo);
        // Cùng giờ, nhưng của profile khác — không được cộng vào.
        seedSession(stranger.getId(), theirs.getId(), twoHoursAgo);
        // Và một hàng KHÔNG thuộc profile nào (nhịp tim khi chưa chọn profile) — fail closed.
        seedSession(caller.getId(), null, twoHoursAgo);

        String label = String.format("%02d:00", twoHoursAgo.getHour());
        mockMvc.perform(get("/api/v1/analytics/session-trends")
                        .header("Authorization", bearerFor(caller, mine.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(24))
                .andExpect(jsonPath("$.data[?(@.time=='" + label + "')].sessions").value(2));
    }

    /** {@code F5} — chưa chọn profile ⇒ mảng rỗng, không phải 24 cột số 0 và không phải lỗi. */
    @Test
    void sessionTrends_returnsEmptyWithoutActiveProfile() throws Exception {
        Profile profile = newProfile("f5_trend_noclaim");
        User caller = newUser("f5_trend_noclaim", profile.getId(), UserRole.ADMIN);
        seedSession(caller.getId(), profile.getId(), LocalDateTime.now().minusHours(1));

        mockMvc.perform(get("/api/v1/analytics/session-trends")
                        .header("Authorization", bearerNoProfile(caller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ───────────────────────────────────────────── F5 · nhật ký sự kiện

    /**
     * {@code F5} — mới nhất lên đầu, tôn trọng {@code limit}, và <b>không bao giờ</b> trả
     * {@code metadata} ({@code H3}).
     */
    @Test
    void eventLogs_newestFirst_respectLimit_andNeverExposeMetadata() throws Exception {
        Profile profile = newProfile("f5_logs");
        User caller = newUser("f5_logs", profile.getId(), UserRole.ADMIN);
        AnalyticsSession session = seedSession(caller.getId(), profile.getId(), LocalDateTime.now());

        LocalDateTime now = LocalDateTime.now();
        seedEvent(session.getId(), caller.getId(), "OLD", "/old", now.minusMinutes(10));
        seedEvent(session.getId(), caller.getId(), "MID", "/mid", now.minusMinutes(5));
        Event newest = eventRepository.save(Event.builder()
                .sessionId(session.getId()).userId(caller.getId())
                .eventType("NEW").featureName("/new")
                .metadata("{\"secret\":\"khong-duoc-lo\"}")
                .createdAt(now).build());

        mockMvc.perform(get("/api/v1/analytics/event-logs")
                        .param("limit", "2")
                        .header("Authorization", bearerFor(caller, profile.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].id").value(newest.getId()))
                .andExpect(jsonPath("$.data[0].event").value("NEW"))
                .andExpect(jsonPath("$.data[1].event").value("MID"))
                // Cột jsonb do client khai tự do KHÔNG được có mặt trong response — một trường thiếu
                // thì không test nào đỏ trừ khi có người đòi nó VẮNG MẶT.
                .andExpect(jsonPath("$.data[0].metadata").doesNotExist());
    }

    /**
     * {@code F5} — sự kiện của profile khác không lọt vào, kể cả khi cùng một người gọi.
     *
     * <p>Lá chắn tenant của {@code Event} chỉ tồn tại sau JOIN sang {@code AnalyticsSession}; bảng
     * này không có cột tenant nào, và {@code WorkspaceScopedRepositoryTest} không soi nó.
     */
    @Test
    void eventLogs_neverLeaksAnotherProfilesEvents() throws Exception {
        Profile mine = newProfile("f5_logs_mine");
        Profile theirs = newProfile("f5_logs_theirs");
        User caller = newUser("f5_logs_caller", mine.getId(), UserRole.ADMIN);
        User stranger = newUser("f5_logs_stranger", theirs.getId(), UserRole.USER);

        AnalyticsSession mySession = seedSession(caller.getId(), mine.getId(), LocalDateTime.now());
        AnalyticsSession theirSession = seedSession(stranger.getId(), theirs.getId(), LocalDateTime.now());
        seedEvent(mySession.getId(), caller.getId(), "MINE", "/mine", LocalDateTime.now());
        seedEvent(theirSession.getId(), stranger.getId(), "THEIRS", "/theirs", LocalDateTime.now());

        mockMvc.perform(get("/api/v1/analytics/event-logs")
                        .header("Authorization", bearerFor(caller, mine.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].event").value("MINE"));
    }

    /**
     * {@code F5} — sự kiện <b>vô chủ</b> ({@code userId IS NULL}) vẫn hiện, với tên {@code "Guest"}.
     *
     * <p>Không phải chuyện lý thuyết: 14/14 hàng {@code Event} trên Neon đều như vậy ({@code P4-28}).
     * Một {@code JOIN} thường thay vì {@code LEFT JOIN} sẽ giấu sạch chúng, và bảng nhật ký sẽ trống
     * trên đúng dữ liệu lịch sử mà nó tồn tại để hiển thị.
     */
    @Test
    void eventLogs_showOwnerlessEventsAsGuest() throws Exception {
        Profile profile = newProfile("f5_guest");
        User caller = newUser("f5_guest", profile.getId(), UserRole.ADMIN);
        AnalyticsSession session = seedSession(caller.getId(), profile.getId(), LocalDateTime.now());
        seedEvent(session.getId(), null, "PAGE_VIEW", "/legacy", LocalDateTime.now());

        mockMvc.perform(get("/api/v1/analytics/event-logs")
                        .header("Authorization", bearerFor(caller, profile.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].user").value("Guest"));
    }

    // ───────────────────────────────────────────── F5 · bản đồ nhiệt

    /**
     * {@code F5} — ma trận 7×24, trọng số {@code ERROR}=10 / {@code REVISION}=5 / còn lại=1, và
     * <b>hàng 0 là Chủ nhật</b>.
     *
     * <p>Ba sự kiện đặt ở CÙNG một thời điểm để ô đích cộng ra đúng 16 — nếu trọng số sai ở bất kỳ
     * loại nào thì con số đó không ra được bằng một tổ hợp khác.
     */
    @Test
    void friction_appliesWeights_andRowZeroIsSunday() throws Exception {
        Profile profile = newProfile("f5_friction");
        User caller = newUser("f5_friction", profile.getId(), UserRole.ADMIN);
        AnalyticsSession session = seedSession(caller.getId(), profile.getId(), LocalDateTime.now());

        LocalDateTime at = LocalDateTime.now().minusHours(1);
        seedEvent(session.getId(), caller.getId(), "ERROR", "/x", at);
        seedEvent(session.getId(), caller.getId(), "REVISION", "/x", at);
        seedEvent(session.getId(), caller.getId(), "PAGE_VIEW", "/x", at);

        int day = at.getDayOfWeek().getValue() % 7;
        int hour = at.getHour();

        mockMvc.perform(get("/api/v1/analytics/friction")
                        .header("Authorization", bearerFor(caller, profile.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(7))
                .andExpect(jsonPath("$.data[0].length()").value(24))
                .andExpect(jsonPath("$.data[" + day + "][" + hour + "]").value(16));
    }

    /** {@code F5} — sự kiện của profile khác không cộng vào ma trận. */
    @Test
    void friction_neverCountsAnotherProfilesEvents() throws Exception {
        Profile mine = newProfile("f5_fr_mine");
        Profile theirs = newProfile("f5_fr_theirs");
        User caller = newUser("f5_fr_caller", mine.getId(), UserRole.ADMIN);
        User stranger = newUser("f5_fr_stranger", theirs.getId(), UserRole.USER);
        AnalyticsSession theirSession = seedSession(stranger.getId(), theirs.getId(), LocalDateTime.now());

        LocalDateTime at = LocalDateTime.now().minusHours(1);
        seedEvent(theirSession.getId(), stranger.getId(), "ERROR", "/x", at);

        int day = at.getDayOfWeek().getValue() % 7;
        int hour = at.getHour();

        mockMvc.perform(get("/api/v1/analytics/friction")
                        .header("Authorization", bearerFor(caller, mine.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[" + day + "][" + hour + "]").value(0));
    }

    // ───────────────────────────────────────────── AUDIT HT-034 · cổng CLIENT

    /**
     * {@code AUDIT HT-034} — cả BA đường đọc phải im lặng trước một tài khoản khách hàng, và ở đây
     * là vế <b>khó</b>: tài khoản là {@code USER} ở cấp hệ thống nhưng {@code CLIENT} <i>trong
     * profile này</i>. Bỏ vế đó là để lọt đúng nhóm người mà bản vá gốc sinh ra để chặn.
     *
     * <p>Ba endpoint trong MỘT test là có chủ đích: guard là một bean dùng chung
     * ({@code AnalyticsCallerGuard}), nên nếu ai đó nới nó ra thì cả ba cùng hở — và một test đọc cả
     * ba làm điều đó hiện ra thành một lần đỏ duy nhất, không phải ba lần đỏ rời rạc dễ bị đọc thành
     * ba chuyện khác nhau.
     */
    @Test
    void allThreeReadEndpoints_returnEmptyForProfileLevelClient() throws Exception {
        Profile profile = newProfile("ht034");
        User client = newUser("ht034_client", profile.getId(), UserRole.USER);
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(client.getId()).profileId(profile.getId()).role(ProfileRole.CLIENT).build());
        User staff = newUser("ht034_staff", profile.getId(), UserRole.USER);
        AnalyticsSession session = seedSession(staff.getId(), profile.getId(), LocalDateTime.now().minusHours(1));
        seedEvent(session.getId(), staff.getId(), "ERROR", "/internal", LocalDateTime.now().minusHours(1));

        String token = bearerFor(client, profile.getId());
        for (String path : List.of("/api/v1/analytics/session-trends",
                "/api/v1/analytics/event-logs",
                "/api/v1/analytics/friction")) {
            mockMvc.perform(get(path).header("Authorization", token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(0));
        }
    }
}
