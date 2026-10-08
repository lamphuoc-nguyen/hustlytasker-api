package xyz.hustlytasker.notification;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.EmailDigestMode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationPreference;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationPreferenceRepository;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.util.NotificationUnsubscribeTokenUtil;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F12 Giai đoạn D — chín route của {@link xyz.hustlytasker.notification.controller.NotificationController}.
 *
 * <p>Xem {@code F12_NOTIFICATIONS_CHECKLIST.md} cho quyết định đứng sau từng hành vi được assert dưới
 * đây. Ba điểm về cách viết test này đáng nói trước:
 *
 * <ol>
 *   <li><b>Mỗi test dựng user riêng.</b> {@code Notification} không có {@code workspaceId}; ranh giới cô
 *       lập duy nhất là {@code userId}, nên "dữ liệu của người khác" là fixture bắt buộc chứ không phải
 *       một case phụ — nó là chính cái ranh giới đang được kiểm.</li>
 *   <li><b>{@code createdAt} phải đặt bằng SQL thô.</b> Nó là {@code @CreatedDate} +
 *       {@code @Column(updatable = false)}: {@code AuditingEntityListener} ghi đè giá trị đặt bằng setter
 *       lúc INSERT, và Hibernate không đưa cột này vào câu UPDATE nào. Giai đoạn B đã ăn đúng quả này và
 *       ghi lại cho Giai đoạn D — không có bước đi vòng này thì mọi dòng cùng một mốc thời gian và phân
 *       trang keyset rơi hết về vế {@code id}, tức test phân trang xanh mà không kiểm được thứ nó nói.</li>
 *   <li><b>Không mock {@code EmailService} ở đây.</b> File này kiểm HTTP contract; luật gác email nằm ở
 *       {@code NotificationEmailGateIntegrationTest}. Profile local chạy {@code NoOpEmailServiceImpl}
 *       ({@code app.email.mock=true}) nên không có thư thật nào đi ra.</li>
 * </ol>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class NotificationApiIntegrationTest {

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

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private NotificationPreferenceRepository preferenceRepository;
    @Autowired private NotificationUnsubscribeTokenUtil unsubscribeTokenUtil;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private EntityManager em;
    /**
     * {@code @Transactional} trên một method helper của chính test class KHÔNG có tác dụng: Spring Test áp
     * annotation đó ở mức TEST METHOD, còn lời gọi {@code this.backdate(...)} là self-invocation không đi
     * qua proxy nào — câu native update sẽ ném {@code TransactionRequired}. Đây đúng cùng một cái bẫy
     * self-invocation mà {@code NotificationEmailGateImpl.maybeSend} đã phải xử lý ở production code.
     */
    @Autowired private TransactionTemplate transactionTemplate;

    private ch.qos.logback.classic.Logger auditLogger;
    private ListAppender<ILoggingEvent> auditAppender;

    @BeforeEach
    void setUp() {
        auditLogger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("AUTH_AUDIT");
        auditAppender = new ListAppender<>();
        auditAppender.start();
        auditLogger.addAppender(auditAppender);
    }

    @AfterEach
    void tearDown() {
        auditLogger.detachAppender(auditAppender);
    }

    private String auditLines() {
        return auditAppender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser() {
        String username = "u_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com").displayName(username)
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private Notification newNotification(User owner, String title, boolean read, boolean archived) {
        return notificationRepository.saveAndFlush(Notification.builder()
                .userId(owner.getId()).type(NotificationType.TASK_ASSIGNED)
                .title(title).body("body of " + title)
                .isRead(read).isArchived(archived)
                .build());
    }

    /** Xem điểm (2) ở javadoc class: chỉ SQL thô mới đặt được {@code createdAt}. */
    void backdate(Notification n, LocalDateTime createdAt) {
        transactionTemplate.executeWithoutResult(status ->
                em.createNativeQuery("update public.\"Notification\" set \"createdAt\" = ?1 where id = ?2")
                        .setParameter(1, createdAt).setParameter(2, n.getId()).executeUpdate());
    }

    // ================================================================= Chuông: list / count

    @Test
    void listReturnsOnlyMyOwnNotificationsNewestFirstWithUnreadCount() throws Exception {
        User me = newUser();
        User stranger = newUser();
        newNotification(stranger, "của người khác", false, false);

        Notification older = newNotification(me, "cũ", false, false);
        Notification newer = newNotification(me, "mới", false, false);
        backdate(older, LocalDateTime.now().minusHours(2));
        backdate(newer, LocalDateTime.now().minusHours(1));

        mockMvc.perform(get("/api/v1/notifications").header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].title").value("mới"))
                .andExpect(jsonPath("$.data.items[1].title").value("cũ"))
                .andExpect(jsonPath("$.data.unreadCount").value(2))
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
    }

    /**
     * Ba field cố ý KHÔNG có trong {@code NotificationResponse}. {@code emailSentAt}/{@code pushSentAt} là
     * sổ sách giao nhận nội bộ — để lộ chúng biến một endpoint đọc thành cách dò xem cổng email đang gác
     * ai; {@code userId} thì luôn là chính người gọi.
     */
    @Test
    void listNeverLeaksInternalDeliveryBookkeeping() throws Exception {
        User me = newUser();
        Notification n = newNotification(me, "có sổ sách", false, false);
        notificationRepository.claimForEmail(n.getId(), LocalDateTime.now());

        mockMvc.perform(get("/api/v1/notifications").header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].emailSentAt").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].pushSentAt").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].metadata").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].userId").doesNotExist());
    }

    @Test
    void unreadOnlyFiltersReadRowsButUnreadCountStillCountsAll() throws Exception {
        User me = newUser();
        newNotification(me, "đã đọc", true, false);
        newNotification(me, "chưa đọc", false, false);

        mockMvc.perform(get("/api/v1/notifications").param("unreadOnly", "true")
                        .header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].title").value("chưa đọc"))
                .andExpect(jsonPath("$.data.unreadCount").value(1));
    }

    @Test
    void archivedRowsAreHiddenFromTheBellAndFromTheUnreadCount() throws Exception {
        User me = newUser();
        newNotification(me, "đã lưu trữ", false, true);

        mockMvc.perform(get("/api/v1/notifications").header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(0))
                .andExpect(jsonPath("$.data.unreadCount").value(0));
    }

    /**
     * VX-NOTIFICATIONS-001 — tab "Archived". Kho lưu trữ là danh sách RIÊNG: mọi danh sách khác bỏ qua nó, và trước đây
     * không có đường nào đọc lại — lưu trữ nhầm là mất dấu. archivedOnly thắng unreadOnly vì hai tab loại trừ nhau.
     */
    @Test
    void archivedOnlyListsExactlyWhatEveryOtherListHides() throws Exception {
        User me = newUser();
        newNotification(me, "còn trong hộp", false, false);
        newNotification(me, "đã lưu trữ", false, true);

        mockMvc.perform(get("/api/v1/notifications").param("archivedOnly", "true")
                        .header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].title").value("đã lưu trữ"));

        // unreadOnly không kéo được dòng đã lưu trữ ra khỏi kho.
        mockMvc.perform(get("/api/v1/notifications").param("archivedOnly", "true").param("unreadOnly", "true")
                        .header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].title").value("đã lưu trữ"));

        // Và danh sách thường vẫn chỉ có dòng chưa lưu trữ — không đổi hành vi cũ.
        mockMvc.perform(get("/api/v1/notifications").header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].title").value("còn trong hộp"));
    }

    @Test
    void cursorPaginationWalksEveryRowExactlyOnce() throws Exception {
        User me = newUser();
        for (int i = 0; i < 3; i++) {
            Notification n = newNotification(me, "n" + i, false, false);
            backdate(n, LocalDateTime.now().minusHours(3 - i));
        }

        String page1 = mockMvc.perform(get("/api/v1/notifications").param("limit", "2")
                        .header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].title").value("n2"))
                .andExpect(jsonPath("$.data.items[1].title").value("n1"))
                .andExpect(jsonPath("$.data.nextCursor").exists())
                .andReturn().getResponse().getContentAsString();

        String cursor = objectMapper.readTree(page1).get("data").get("nextCursor").asString();

        // Trang cuối: hết dữ liệu thì nextCursor phải là null, không phải một con trỏ trỏ vào hư không —
        // client dùng chính nó làm điều kiện dừng.
        mockMvc.perform(get("/api/v1/notifications").param("limit", "2").param("cursor", cursor)
                        .header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].title").value("n0"))
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
    }

    /**
     * C-2 của ErrorCode: con trỏ rác là 400, KHÔNG phải "im lặng quay về trang đầu". Trả trang đầu sẽ
     * khiến client lặp vô hạn qua cùng 20 dòng mà không có tín hiệu nào.
     */
    @Test
    void aGarbageCursorIsRejectedInsteadOfSilentlyRestartingPagination() throws Exception {
        User me = newUser();

        mockMvc.perform(get("/api/v1/notifications").param("cursor", "khong-phai-base64!!")
                        .header("Authorization", bearerFor(me)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1195));

        // Base64 hợp lệ nhưng bên trong không phải "createdAt|id" — decode được, parse thì không.
        String wellFormedButMeaningless = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("khong-co-dau-gach-dung".getBytes());
        mockMvc.perform(get("/api/v1/notifications").param("cursor", wellFormedButMeaningless)
                        .header("Authorization", bearerFor(me)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1195));
    }

    @Test
    void unreadCountEndpointAgreesWithTheListEndpoint() throws Exception {
        User me = newUser();
        newNotification(me, "a", false, false);
        newNotification(me, "b", false, false);
        newNotification(me, "c", true, false);

        mockMvc.perform(get("/api/v1/notifications/unread-count").header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unreadCount").value(2));
    }

    // ================================================================= Chuông: mark / archive / clear

    @Test
    void markReadFlipsExactlyOneRow() throws Exception {
        User me = newUser();
        Notification target = newNotification(me, "sẽ đọc", false, false);
        Notification other = newNotification(me, "vẫn chưa đọc", false, false);

        mockMvc.perform(patch("/api/v1/notifications/" + target.getId() + "/read")
                        .with(csrf()).header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isRead").value(true));

        assertTrue(notificationRepository.findById(target.getId()).orElseThrow().isRead());
        assertFalse(notificationRepository.findById(other.getId()).orElseThrow().isRead());
    }

    @Test
    void markAllReadReportsHowManyRowsItActuallyChanged() throws Exception {
        User me = newUser();
        newNotification(me, "a", false, false);
        newNotification(me, "b", false, false);
        newNotification(me, "đã đọc rồi", true, false);

        mockMvc.perform(post("/api/v1/notifications/read-all")
                        .with(csrf()).header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.updated").value(2));

        // Gọi lần hai: không còn gì để đổi, và đó là 0 chứ không phải lỗi.
        mockMvc.perform(post("/api/v1/notifications/read-all")
                        .with(csrf()).header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.updated").value(0));
    }

    /**
     * State diagram §4: lưu trữ đặt LUÔN {@code isRead = true}, kể cả trên một dòng đang chưa đọc. Thiếu
     * vế đó thì con số trên chuông đếm một dòng không cách nào bấm tới được nữa.
     */
    @Test
    void archivingAnUnreadRowAlsoMarksItRead() throws Exception {
        User me = newUser();
        Notification n = newNotification(me, "chưa đọc rồi lưu trữ", false, false);

        mockMvc.perform(post("/api/v1/notifications/" + n.getId() + "/archive")
                        .with(csrf()).header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isArchived").value(true))
                .andExpect(jsonPath("$.data.isRead").value(true));

        mockMvc.perform(get("/api/v1/notifications/unread-count").header("Authorization", bearerFor(me)))
                .andExpect(jsonPath("$.data.unreadCount").value(0));
    }

    @Test
    void clearArchivedHardDeletesOnlyArchivedRowsAndIsAudited() throws Exception {
        User me = newUser();
        Notification kept = newNotification(me, "còn giữ", false, false);
        newNotification(me, "dọn đi", true, true);

        mockMvc.perform(delete("/api/v1/notifications/archived")
                        .with(csrf()).header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(1));

        assertTrue(notificationRepository.findById(kept.getId()).isPresent(),
                "dòng chưa lưu trữ không được đụng tới");
        assertEquals(1, notificationRepository.findFirstPage(me.getId(),
                org.springframework.data.domain.PageRequest.of(0, 10)).size());
        // XOÁ CỨNG là ngoại lệ có chủ đích của dự án, nên nó có audit — xem javadoc service.
        assertTrue(auditLines().contains("event=NOTIFICATION_ARCHIVED_CLEARED"), auditLines());
    }

    // ================================================================= IDOR

    /**
     * 404 ĐỒNG NHẤT cho "không tồn tại" và "của người khác" — không có cách nào dò xem một id có tồn tại
     * hay không. Cùng kỷ luật mọi module trước.
     */
    @Test
    void anotherUsersNotificationIsIndistinguishableFromANonExistentOne() throws Exception {
        User me = newUser();
        User stranger = newUser();
        Notification theirs = newNotification(stranger, "không phải của tôi", false, false);
        String randomId = UUID.randomUUID().toString();

        for (String id : new String[]{theirs.getId(), randomId}) {
            mockMvc.perform(patch("/api/v1/notifications/" + id + "/read")
                            .with(csrf()).header("Authorization", bearerFor(me)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(1193));

            mockMvc.perform(post("/api/v1/notifications/" + id + "/archive")
                            .with(csrf()).header("Authorization", bearerFor(me)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(1193));
        }

        assertFalse(notificationRepository.findById(theirs.getId()).orElseThrow().isRead(),
                "dòng của người khác không được đổi trạng thái");
    }

    @Test
    void markAllReadAndClearArchivedNeverTouchAnotherUsersRows() throws Exception {
        User me = newUser();
        User stranger = newUser();
        Notification theirUnread = newNotification(stranger, "chưa đọc của họ", false, false);
        Notification theirArchived = newNotification(stranger, "lưu trữ của họ", true, true);
        newNotification(me, "của tôi", false, false);

        mockMvc.perform(post("/api/v1/notifications/read-all")
                .with(csrf()).header("Authorization", bearerFor(me))).andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/notifications/archived")
                .with(csrf()).header("Authorization", bearerFor(me))).andExpect(status().isOk());

        assertFalse(notificationRepository.findById(theirUnread.getId()).orElseThrow().isRead());
        assertTrue(notificationRepository.findById(theirArchived.getId()).isPresent(),
                "xoá cứng của tôi không được chạm dòng đã lưu trữ của người khác");
    }

    @Test
    void everyNotificationRouteRequiresASession() throws Exception {
        mockMvc.perform(get("/api/v1/notifications")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/notifications/unread-count")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/notifications/preferences")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/notifications/read-all").with(csrf()))
                .andExpect(status().isUnauthorized());
    }

    // ================================================================= Preferences (msg#43-47)

    @Test
    void preferencesReturnSchemaDefaultsWhenTheUserHasNeverOpenedTheSettingsPage() throws Exception {
        User me = newUser();

        mockMvc.perform(get("/api/v1/notifications/preferences").header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailEnabled").value(true))
                .andExpect(jsonPath("$.data.emailDigestMode").value("REALTIME"))
                .andExpect(jsonPath("$.data.quietHoursStart").doesNotExist());

        assertTrue(preferenceRepository.findByUserId(me.getId()).isEmpty(),
                "ĐỌC preference không được tạo dòng — mặc định là của schema, không phải của một row");
    }

    @Test
    void patchingOneFieldLeavesTheOthersAlone() throws Exception {
        User me = newUser();
        patchPreferences(me, Map.of("emailDigestMode", "HOURLY", "quietHoursStart", 22, "quietHoursEnd", 7))
                .andExpect(status().isOk());

        // Chỉ đổi emailEnabled: giờ im lặng và digest mode phải còn nguyên (ngữ nghĩa PATCH, null = giữ).
        patchPreferences(me, Map.of("emailEnabled", false))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailEnabled").value(false))
                .andExpect(jsonPath("$.data.emailDigestMode").value("HOURLY"))
                .andExpect(jsonPath("$.data.quietHoursStart").value(22))
                .andExpect(jsonPath("$.data.quietHoursEnd").value(7));

        assertTrue(auditLines().contains("event=NOTIFICATION_PREFERENCE_UPDATED"), auditLines());
    }

    /** C-6: {@code null} đã mang nghĩa "giữ nguyên", nên xoá giờ im lặng cần một tín hiệu tường minh. */
    @Test
    void clearQuietHoursWipesBothColumns() throws Exception {
        User me = newUser();
        patchPreferences(me, Map.of("quietHoursStart", 22, "quietHoursEnd", 7)).andExpect(status().isOk());

        patchPreferences(me, Map.of("clearQuietHours", true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.quietHoursStart").doesNotExist())
                .andExpect(jsonPath("$.data.quietHoursEnd").doesNotExist());
    }

    @Test
    void clearingAndSettingQuietHoursInOneRequestIsRejectedInsteadOfPickingASide() throws Exception {
        User me = newUser();

        patchPreferences(me, Map.of("clearQuietHours", true, "quietHoursStart", 9))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1196));

        assertTrue(preferenceRepository.findByUserId(me.getId()).isEmpty(),
                "yêu cầu mâu thuẫn không được ghi gì cả");
    }

    /**
     * B-2: hai nhánh {@code alt} msg#43/#44 bị bean validation chặn TRỌN VẸN, nên chúng cố ý không có
     * {@code ErrorCode} riêng. Test này ghim rằng chúng vẫn thật sự bị chặn — nếu ai đó gỡ
     * {@code @Pattern}/{@code @Min}, lý lẽ "không cần mint mã" sập theo mà không có gì báo.
     */
    @Test
    void beanValidationAloneBlocksBothInvalidPreferenceBranches() throws Exception {
        User me = newUser();

        patchPreferences(me, Map.of("emailDigestMode", "WEEKLY")).andExpect(status().isBadRequest());
        patchPreferences(me, Map.of("quietHoursStart", 24)).andExpect(status().isBadRequest());
        patchPreferences(me, Map.of("quietHoursEnd", -1)).andExpect(status().isBadRequest());

        assertTrue(preferenceRepository.findByUserId(me.getId()).isEmpty());
    }

    /** {@code start > end} là khoảng vắt qua nửa đêm — HỢP LỆ, không phải dữ liệu hỏng. */
    @Test
    void aQuietHoursWindowThatWrapsAroundMidnightIsAccepted() throws Exception {
        User me = newUser();

        patchPreferences(me, Map.of("quietHoursStart", 22, "quietHoursEnd", 7))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.quietHoursStart").value(22))
                .andExpect(jsonPath("$.data.quietHoursEnd").value(7));
    }

    @Test
    void preferencesOfOneUserAreInvisibleToAnother() throws Exception {
        User me = newUser();
        User stranger = newUser();
        patchPreferences(stranger, Map.of("emailDigestMode", "DAILY")).andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/notifications/preferences").header("Authorization", bearerFor(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailDigestMode").value("REALTIME"));
    }

    // ================================================================= Huỷ nhận (msg#69-72)

    /**
     * C-1 — GET CHỈ xem trước. Đây là vế quan trọng nhất của cả nhóm test này: nhiều email client và cổng
     * quét thư tự nạp trước mọi link trong thư, nên một GET có tác dụng phụ sẽ huỷ nhận thư hộ người ta
     * trước khi họ kịp đọc lá thư đó.
     */
    @Test
    void previewingTheUnsubscribeLinkChangesNothing() throws Exception {
        User me = newUser();
        String token = unsubscribeTokenUtil.mint(me.getId());

        mockMvc.perform(get("/api/v1/notifications/unsubscribe").param("token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailEnabled").value(true));

        assertTrue(preferenceRepository.findByUserId(me.getId()).isEmpty(),
                "GET xem trước không được ghi một dòng preference nào");
    }

    @Test
    void previewNeverEchoesBackWhoTheTokenBelongsTo() throws Exception {
        User me = newUser();
        String token = unsubscribeTokenUtil.mint(me.getId());

        // Token nằm trong một lá thư có thể bị chuyển tiếp; trả về địa chỉ/id biến endpoint công khai này
        // thành cách xác nhận "token này thuộc về ai".
        mockMvc.perform(get("/api/v1/notifications/unsubscribe").param("token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").doesNotExist())
                .andExpect(jsonPath("$.data.userId").doesNotExist());
    }

    @Test
    void postingTheUnsubscribeTokenTurnsEmailOffAndIsAudited() throws Exception {
        User me = newUser();
        String token = unsubscribeTokenUtil.mint(me.getId());

        postUnsubscribe(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailEnabled").value(false));

        assertFalse(preferenceRepository.findByUserId(me.getId()).orElseThrow().isEmailEnabled());
        assertTrue(auditLines().contains("event=NOTIFICATION_UNSUBSCRIBED"), auditLines());
    }

    /**
     * msg#71 chỉ đặt {@code emailEnabled = false} và KHÔNG đụng {@code emailDigestMode}. Đó chính là lý do
     * {@code findDigestSubscribers} phải lọc CẢ HAI vế — người này vẫn còn mode HOURLY trên hàng dữ liệu.
     */
    @Test
    void unsubscribingLeavesTheDigestModeUntouched() throws Exception {
        User me = newUser();
        patchPreferences(me, Map.of("emailDigestMode", "HOURLY")).andExpect(status().isOk());

        postUnsubscribe(unsubscribeTokenUtil.mint(me.getId())).andExpect(status().isOk());

        NotificationPreference pref = preferenceRepository.findByUserId(me.getId()).orElseThrow();
        assertFalse(pref.isEmailEnabled());
        assertEquals(EmailDigestMode.HOURLY, pref.getEmailDigestMode(),
                "huỷ nhận không đổi mode — và vì thế cron digest phải tự lọc emailEnabled");
        assertTrue(preferenceRepository.findDigestSubscribers(EmailDigestMode.HOURLY).stream()
                        .noneMatch(p -> p.getUserId().equals(me.getId())),
                "msg#62: người đã huỷ nhận phải rơi khỏi danh sách nhận digest");
    }

    /** Bấm lại link cũ lần thứ hai vẫn 200, không phải lỗi — cùng khuôn F08 D3. */
    @Test
    void replayingTheSameUnsubscribeLinkIsStillOk() throws Exception {
        User me = newUser();
        String token = unsubscribeTokenUtil.mint(me.getId());

        postUnsubscribe(token).andExpect(status().isOk());
        postUnsubscribe(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailEnabled").value(false));
    }

    @Test
    void aTamperedOrForeignTokenIsRejectedOnBothRoutes() throws Exception {
        User me = newUser();
        String token = unsubscribeTokenUtil.mint(me.getId());
        String tampered = token.substring(0, token.length() - 3) + "aaa";

        mockMvc.perform(get("/api/v1/notifications/unsubscribe").param("token", tampered))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1194));
        postUnsubscribe(tampered)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1194));
        postUnsubscribe("hoan-toan-khong-phai-jwt")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1194));
    }

    /**
     * Hai KHÔNG GIAN TOKEN tách biệt bằng claim {@code purpose}, dù ký bằng CÙNG một {@code JWT_SECRET}.
     * Một access token của phiên đăng nhập có chữ ký HỢP LỆ vẫn phải bị từ chối ở đây — nếu không, bất kỳ
     * chỗ nào rò một access token cũng thành một cách tắt email của người ta.
     */
    @Test
    void aValidlySignedSessionTokenIsNotAcceptedAsAnUnsubscribeToken() throws Exception {
        User me = newUser();
        String sessionToken = jwtUtil.generateAccessToken(me.getId(), me.getRole().name(), me.getSessionVersion());

        postUnsubscribe(sessionToken)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1194));
        assertTrue(preferenceRepository.findByUserId(me.getId()).isEmpty());
    }

    /** Hai route này công khai: phải qua được CẢ publicPaths LẪN csrf.ignoringRequestMatchers. */
    @Test
    void bothUnsubscribeRoutesWorkWithNoSessionAtAll() throws Exception {
        User me = newUser();
        String token = unsubscribeTokenUtil.mint(me.getId());

        mockMvc.perform(get("/api/v1/notifications/unsubscribe").param("token", token))
                .andExpect(status().isOk());
        // KHÔNG có .with(csrf()) và KHÔNG có Authorization — đúng cách một trang huỷ nhận thật gọi vào.
        mockMvc.perform(post("/api/v1/notifications/unsubscribe")
                        .contentType("application/json")
                        .content("{\"token\":\"" + token + "\"}"))
                .andExpect(status().isOk());
    }

    // ================================================================= helpers

    private org.springframework.test.web.servlet.ResultActions patchPreferences(User user, Map<String, ?> body)
            throws Exception {
        return mockMvc.perform(patch("/api/v1/notifications/preferences")
                .with(csrf()).header("Authorization", bearerFor(user))
                .contentType("application/json")
                .content(objectMapper.writeValueAsString(new HashMap<>(body))));
    }

    private org.springframework.test.web.servlet.ResultActions postUnsubscribe(String token) throws Exception {
        return mockMvc.perform(post("/api/v1/notifications/unsubscribe")
                .with(csrf())
                .contentType("application/json")
                .content(objectMapper.writeValueAsString(Map.of("token", token))));
    }
}
