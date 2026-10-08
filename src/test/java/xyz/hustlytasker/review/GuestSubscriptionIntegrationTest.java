package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import xyz.hustlytasker.auth.service.MailBrand;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.review.entity.GuestDecision;
import xyz.hustlytasker.review.entity.GuestEmailVerification;
import xyz.hustlytasker.review.entity.GuestSubscription;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.GuestEmailVerificationRepository;
import xyz.hustlytasker.review.repository.GuestSubscriptionRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.GuestSubscriptionService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F08 Giai đoạn D — đăng ký nhận thư của khách: D1 (pending khi có quyết định), D2 (PIN), D3 (huỷ),
 * D4 (gửi thư cho đúng tập A11). Cùng khuôn MockMvc/Testcontainers với
 * {@code GuestDecisionIntegrationTest}, và cũng không có một dòng JWT nào.
 *
 * <p><b>{@code EmailService} là {@code @MockitoBean}, và đó là cách duy nhất đọc được mã PIN.</b>
 * Mã chỉ tồn tại ở hai nơi: trong lá thư gửi đi, và dưới dạng sha256 trong DB — cố ý, để một lần
 * đọc log hay dump DB không lộ mã đang sống. Test lấy nó qua {@link ArgumentCaptor} chứ không đi
 * cửa sau nào (không đọc thẳng codeHash, không hạ cấp thuật toán băm cho test).
 *
 * <p><b>Mỗi test một IP và một email riêng</b> — cùng lý do đã ghi ở
 * {@code GuestDecisionIntegrationTest}: mọi limiter của cụm này key theo IP hoặc email, và cả file
 * dùng chung một Redis.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class GuestSubscriptionIntegrationTest {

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

    /** Xem javadoc class — đây là cửa duy nhất để test đọc được mã PIN. */
    @MockitoBean
    private EmailService emailService;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private GuestSubscriptionRepository subscriptionRepository;
    @Autowired private GuestEmailVerificationRepository verificationRepository;
    @Autowired private GuestSubscriptionService guestSubscriptionService;

    private static final String BASE = "/api/v1/review/share/";

    // ---- fixtures ------------------------------------------------------------------------------

    private static String guestIp() {
        return "203.0.113." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1);
    }

    private static String guestEmail() {
        return "khach-" + UUID.randomUUID() + "@example.com";
    }

    private record Scene(Workspace workspace, User staff, Task task, ReviewAsset asset,
                         ReviewVersion head, ShareLink share) {
    }

    private Scene newScene() {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        String username = "u_" + UUID.randomUUID();
        User staff = userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        Task task = taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID()).status(TaskStatusCatalog.REVIEW_A5)
                .workspaceId(ws.getId()).assigneeId(staff.getId()).value(BigDecimal.ZERO).build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder()
                .workspaceId(ws.getId()).name("root").path("/").depth(0)
                .systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(ws.getId()).taskId(task.getId())
                .name("Bản dựng cuối").mediaKind(ReviewMediaKind.VIDEO)
                .createdById(staff.getId()).build());
        ReviewVersion head = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(1).workspaceId(ws.getId())
                .fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW).uploaderId(staff.getId()).build());
        asset.setCurrentVersionId(head.getId());
        asset = assetRepository.save(asset);

        ShareLink share = shareLinkRepository.save(ShareLink.builder()
                .slug("s-" + UUID.randomUUID()).workspaceId(ws.getId()).createdById(staff.getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true)
                .showAllVersions(false).build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), share.getId(), asset.getId());
        return new Scene(ws, staff, task, asset, head, share);
    }

    // ---- request helpers -----------------------------------------------------------------------

    private MockHttpServletRequestBuilder decision(Scene scene, String ip, String email, GuestDecision decision) {
        var body = new java.util.HashMap<String, Object>();
        body.put("versionId", scene.head().getId());
        body.put("decision", decision.name());
        body.put("guestName", "Khách Test");
        body.put("guestEmail", email);
        return post(BASE + scene.share().getSlug() + "/decision")
                .with(csrf()).header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
    }

    private MockHttpServletRequestBuilder requestPin(Scene scene, String ip, String email) {
        return post(BASE + scene.share().getSlug() + "/subscribe/request-pin")
                .with(csrf()).header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(java.util.Map.of("email", email)));
    }

    private MockHttpServletRequestBuilder verifyPin(Scene scene, String ip, String email, String code) {
        return post(BASE + scene.share().getSlug() + "/subscribe/verify-pin")
                .with(csrf()).header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(java.util.Map.of("email", email, "code", code)));
    }

    /** Mã PIN mới nhất mà hệ thống đã gửi cho địa chỉ này — xem javadoc class. */
    private String capturePin(String email) {
        ArgumentCaptor<String> pin = ArgumentCaptor.forClass(String.class);
        verify(emailService, org.mockito.Mockito.atLeastOnce())
                .sendGuestSubscriptionPin(eq(email), pin.capture(), any(), any());
        return pin.getValue();
    }

    private GuestSubscription subscriptionOf(String email, Scene scene) {
        return subscriptionRepository.findByEmailAndAssetId(email, scene.asset().getId()).orElseThrow();
    }

    // ================================================================================ D1

    @Test
    void aDecisionCreatesAPendingSubscriptionThatIsNotYetAllowedToReceiveMail() throws Exception {
        Scene scene = newScene();
        String email = guestEmail();

        mockMvc.perform(decision(scene, guestIp(), email, GuestDecision.APPROVE))
                .andExpect(status().isOk());

        GuestSubscription subscription = subscriptionOf(email, scene);
        // A12, cái mà cả V10 tồn tại vì nó: cú bấm duyệt KHÔNG được tự đóng dấu verifiedAt.
        assertNull(subscription.getVerifiedAt(), "quyết định chỉ tạo pending, không được tự xác minh");
        assertNull(subscription.getUnsubscribedAt());
        assertNotNull(subscription.getUnsubscribeToken(), "cột NOT NULL — thiếu là INSERT nổ ở prod");

        // A11: pending KHÔNG có mặt trong tập nhận thư.
        assertTrue(subscriptionRepository.findActiveRecipients(scene.asset().getId()).isEmpty(),
                "một đăng ký chờ xác minh không bao giờ được nhận thư");

        verify(emailService, times(1)).sendGuestSubscriptionPin(eq(email), anyString(), any(), any());
    }

    @Test
    void asecondDecisionNeitherDuplicatesTheRowNorSendsASecondPin() throws Exception {
        Scene scene = newScene();
        String email = guestEmail();
        String ip = guestIp();

        mockMvc.perform(decision(scene, ip, email, GuestDecision.APPROVE)).andExpect(status().isOk());
        // Bấm lại đúng nút cũ — nhánh no-op của C3. Vẫn đi qua msg#49.
        mockMvc.perform(decision(scene, ip, email, GuestDecision.APPROVE)).andExpect(status().isOk());

        assertEquals(1, subscriptionRepository.findAll().stream()
                        .filter(s -> s.getAssetId().equals(scene.asset().getId())).count(),
                "UNIQUE (email, assetId) + ON CONFLICT DO NOTHING phải chặn dòng thứ hai");
        // Đây là vế dễ hỏng nhất: nếu bỏ nhánh `inserted == 1` thì mỗi cú bấm là một lá thư nữa.
        verify(emailService, times(1)).sendGuestSubscriptionPin(eq(email), anyString(), any(), any());
    }

    // ================================================================================ D2

    @Test
    void theRightPinStampsVerifiedAtAndOnlyThenIsTheGuestARecipient() throws Exception {
        Scene scene = newScene();
        String email = guestEmail();
        String ip = guestIp();

        mockMvc.perform(decision(scene, ip, email, GuestDecision.APPROVE)).andExpect(status().isOk());
        String pin = capturePin(email);

        mockMvc.perform(verifyPin(scene, ip, email, pin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("VERIFIED"))
                .andExpect(jsonPath("$.data.affected").value(1));

        assertNotNull(subscriptionOf(email, scene).getVerifiedAt());
        List<GuestSubscription> recipients = subscriptionRepository.findActiveRecipients(scene.asset().getId());
        assertEquals(1, recipients.size());
        assertEquals(email, recipients.get(0).getEmail());
    }

    /**
     * <b>Bài test mà D2 nêu đích danh</b> — bẫy F01-12. Nhánh sai mã ném {@code AppException} SAU khi
     * ghi {@code attempts + 1}; thiếu {@code noRollbackFor} thì exception cuốn theo cả lượt ghi và bộ
     * đếm vĩnh viễn bằng 0, tức cap 5 lần không bao giờ có hiệu lực.
     *
     * <p>PHẢI đi qua HTTP thật: gọi thẳng method trong unit test là bỏ qua proxy
     * {@code @Transactional}, tức bỏ qua đúng thứ đang được kiểm.
     */
    @Test
    void aWrongPinPersistsTheAttemptCounterInsteadOfRollingItBackWithTheException() throws Exception {
        Scene scene = newScene();
        String email = guestEmail();
        String ip = guestIp();

        mockMvc.perform(requestPin(scene, ip, email)).andExpect(status().isOk());

        mockMvc.perform(verifyPin(scene, ip, email, "000000"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1168));

        GuestEmailVerification verification = verificationRepository.findAll().stream()
                .filter(v -> v.getEmail().equals(email))
                .findFirst().orElseThrow();
        assertEquals(1, verification.getAttempts(),
                "attempts phải sống sót qua exception — không thì cap 5 lần chỉ là chữ trong javadoc");
        assertNull(verification.getConsumedAt(), "mới sai 1 lần thì mã chưa được chết");
    }

    @Test
    void theFifthWrongPinBurnsTheCodeAndSaysWhy() throws Exception {
        Scene scene = newScene();
        String email = guestEmail();
        String ip = guestIp();

        mockMvc.perform(requestPin(scene, ip, email)).andExpect(status().isOk());

        for (int i = 1; i <= 4; i++) {
            mockMvc.perform(verifyPin(scene, ip, email, "00000" + i))
                    .andExpect(jsonPath("$.code").value(1168));
        }
        // Lần thứ 5: mã chết, và mã lỗi ĐỔI — khách cần biết vì sao xin mã mới là bắt buộc.
        mockMvc.perform(verifyPin(scene, ip, email, "000005"))
                .andExpect(jsonPath("$.code").value(1169));

        // Ngay cả mã ĐÚNG cũng không dùng được nữa: hàng đã bị đánh dấu tiêu thụ.
        String pin = capturePin(email);
        mockMvc.perform(verifyPin(scene, ip, email, pin))
                .andExpect(jsonPath("$.code").value(1168));

        assertNull(subscriptionRepository.findByEmailAndAssetId(email, scene.asset().getId()).orElse(null),
                "chưa từng có quyết định nào nên cũng không có đăng ký nào — chỉ có mã PIN");
    }

    /**
     * A7 nguyên tắc namespacing, áp cho PIN: mã phát ra trên link này chỉ đóng dấu cho đăng ký sinh
     * ra từ chính link này. Không có mệnh đề {@code shareLinkId} trong {@code markVerified} thì một
     * khách xác minh trên link công khai của mình sẽ kích hoạt luôn đăng ký trên mọi link khác.
     */
    @Test
    void aPinFromOneShareDoesNotVerifySubscriptionsBornOnAnother() throws Exception {
        Scene sceneA = newScene();
        Scene sceneB = newScene();
        String email = guestEmail();
        String ip = guestIp();

        mockMvc.perform(decision(sceneA, ip, email, GuestDecision.APPROVE)).andExpect(status().isOk());
        mockMvc.perform(decision(sceneB, ip, email, GuestDecision.APPROVE)).andExpect(status().isOk());

        // Mã của link A.
        mockMvc.perform(requestPin(sceneA, ip, email)).andExpect(status().isOk());
        String pinA = capturePin(email);
        mockMvc.perform(verifyPin(sceneA, ip, email, pinA)).andExpect(status().isOk());

        assertNotNull(subscriptionOf(email, sceneA).getVerifiedAt(), "đăng ký của link A phải được đóng dấu");
        assertNull(subscriptionOf(email, sceneB).getVerifiedAt(),
                "đăng ký sinh ra từ link B KHÔNG được ăn theo mã của link A");
    }

    // ================================================================================ D4

    @Test
    void notifyGuestsReachesVerifiedSubscribersOnlyAndSkipsPendingAndUnsubscribed() throws Exception {
        Scene scene = newScene();
        String verified = guestEmail();
        String pending = guestEmail();
        String unsubscribed = guestEmail();

        // 1. Người đã xác minh.
        mockMvc.perform(decision(scene, guestIp(), verified, GuestDecision.APPROVE)).andExpect(status().isOk());
        String ipVerified = guestIp();
        mockMvc.perform(verifyPin(scene, ipVerified, verified, capturePin(verified))).andExpect(status().isOk());

        // 2. Người mới bấm quyết định, chưa nhập mã.
        mockMvc.perform(decision(scene, guestIp(), pending, GuestDecision.APPROVE)).andExpect(status().isOk());

        // 3. Người đã xác minh RỒI tự huỷ.
        mockMvc.perform(decision(scene, guestIp(), unsubscribed, GuestDecision.APPROVE)).andExpect(status().isOk());
        mockMvc.perform(verifyPin(scene, guestIp(), unsubscribed, capturePin(unsubscribed))).andExpect(status().isOk());
        String token = subscriptionOf(unsubscribed, scene).getUnsubscribeToken();
        mockMvc.perform(post(BASE + "unsubscribe").with(csrf()).header("X-Forwarded-For", guestIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("token", token))))
                .andExpect(status().isOk());

        guestSubscriptionService.notifyGuestsOfAsset(scene.asset().getId(), scene.share().getSlug());

        verify(emailService, times(1))
                .sendGuestAssetReadyEmail(eq(verified), anyString(), anyString(), anyString(), any());
        verify(emailService, never())
                .sendGuestAssetReadyEmail(eq(pending), anyString(), anyString(), anyString(), any());
        verify(emailService, never())
                .sendGuestAssetReadyEmail(eq(unsubscribed), anyString(), anyString(), anyString(), any());
    }

    @Test
    void anAssetWithNoVerifiedSubscriberSendsNothingAndIsNotAnError() {
        Scene scene = newScene();

        guestSubscriptionService.notifyGuestsOfAsset(scene.asset().getId(), scene.share().getSlug());

        verify(emailService, never()).sendGuestAssetReadyEmail(anyString(), anyString(), anyString(), anyString(), any());
    }

    // ================================================================================ D3

    @Test
    void theUnsubscribePreviewMasksTheAddressAndChangesNothing() throws Exception {
        Scene scene = newScene();
        String email = guestEmail();
        mockMvc.perform(decision(scene, guestIp(), email, GuestDecision.APPROVE)).andExpect(status().isOk());
        String token = subscriptionOf(email, scene).getUnsubscribeToken();

        mockMvc.perform(get(BASE + "unsubscribe").param("token", token).header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assetName").value("Bản dựng cuối"))
                .andExpect(jsonPath("$.data.alreadyUnsubscribed").value(false))
                // Địa chỉ đầy đủ KHÔNG được trả về: thư có thể đã bị chuyển tiếp cho người khác.
                .andExpect(jsonPath("$.data.maskedEmail").value(org.hamcrest.Matchers.containsString("*****")));

        // GET là xem trước, không có tác dụng phụ — đây là lý do endpoint này tồn tại tách khỏi POST.
        assertNull(subscriptionOf(email, scene).getUnsubscribedAt());
    }

    @Test
    void unsubscribingTwiceIsAQuietTwoHundredNotAnError() throws Exception {
        Scene scene = newScene();
        String email = guestEmail();
        mockMvc.perform(decision(scene, guestIp(), email, GuestDecision.APPROVE)).andExpect(status().isOk());
        String token = subscriptionOf(email, scene).getUnsubscribeToken();

        var body = objectMapper.writeValueAsString(java.util.Map.of("token", token));
        mockMvc.perform(post(BASE + "unsubscribe").with(csrf()).header("X-Forwarded-For", guestIp())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.affected").value(1));

        LocalDateTime firstStamp = subscriptionOf(email, scene).getUnsubscribedAt();
        assertNotNull(firstStamp);

        // Khách bấm lại link cũ trong hộp thư vài tuần sau — không phải lỗi, và không được dời mốc.
        mockMvc.perform(post(BASE + "unsubscribe").with(csrf()).header("X-Forwarded-For", guestIp())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNSUBSCRIBED"))
                .andExpect(jsonPath("$.data.affected").value(0));
        assertEquals(firstStamp, subscriptionOf(email, scene).getUnsubscribedAt());
    }

    /**
     * <b>Ngoại lệ có chủ đích của quyết định "ws vào thùng rác thì link chết"</b> (user, 2026-08-26).
     * Mọi đường khác của khách đóng lại cùng lúc với workspace; huỷ đăng ký thì KHÔNG.
     *
     * <p>Lý do là một chiều thôi: nếu chặn, người đang nhận thư mất cách duy nhất để dừng nó một
     * cách tử tế, và thứ còn lại cho họ là nút "spam" — thứ làm hỏng danh tiếng gửi thư của cả
     * domain. Đây cũng là lý do D3 cố ý không đi qua cổng share (xem † trong bảng F6).
     */
    @Test
    void unsubscribingStillWorksAfterTheWorkspaceGoesToTheTrash() throws Exception {
        Scene scene = newScene();
        String email = guestEmail();
        String ip = guestIp();

        mockMvc.perform(decision(scene, ip, email, GuestDecision.APPROVE)).andExpect(status().isOk());
        String token = subscriptionOf(email, scene).getUnsubscribeToken();

        Workspace ws = scene.workspace();
        ws.setStatus(WorkspaceStatus.SOFT_DELETED);
        workspaceRepository.save(ws);

        // Đối chứng: đường khách khác đã đóng.
        mockMvc.perform(requestPin(scene, guestIp(), guestEmail()))
                .andExpect(jsonPath("$.code").value(1159));

        // Nhưng huỷ đăng ký thì vẫn phải chạy — cả xem trước lẫn huỷ thật.
        mockMvc.perform(get(BASE + "unsubscribe").param("token", token).header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk());
        mockMvc.perform(post(BASE + "unsubscribe").with(csrf()).header("X-Forwarded-For", guestIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("token", token))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.affected").value(1));

        assertNotNull(subscriptionOf(email, scene).getUnsubscribedAt());
    }

    @Test
    void anUnknownUnsubscribeTokenIsNotFound() throws Exception {
        mockMvc.perform(get(BASE + "unsubscribe").param("token", "khong-ton-tai")
                        .header("X-Forwarded-For", guestIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1170));
    }

    /**
     * Bất biến 3 của cụm, và là cái đắt nhất nếu hỏng: gửi thư cho người đã nói không. Khách huỷ
     * đăng ký rồi quay lại bấm duyệt tiếp — {@code ON CONFLICT DO NOTHING} phải giữ nguyên dòng đã
     * huỷ chứ không ghi đè nó thành một dòng pending mới.
     */
    @Test
    void aNewDecisionDoesNotQuietlyResurrectAnUnsubscribedRow() throws Exception {
        Scene scene = newScene();
        String email = guestEmail();
        String ip = guestIp();

        mockMvc.perform(decision(scene, ip, email, GuestDecision.APPROVE)).andExpect(status().isOk());
        String token = subscriptionOf(email, scene).getUnsubscribeToken();
        mockMvc.perform(post(BASE + "unsubscribe").with(csrf()).header("X-Forwarded-For", ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("token", token))))
                .andExpect(status().isOk());

        mockMvc.perform(decision(scene, ip, email, GuestDecision.REQUEST_CHANGES)).andExpect(status().isOk());

        GuestSubscription after = subscriptionOf(email, scene);
        assertNotNull(after.getUnsubscribedAt(), "dòng đã huỷ phải giữ nguyên dấu huỷ");
        assertTrue(subscriptionRepository.findActiveRecipients(scene.asset().getId()).isEmpty());
        // Và cũng không có lá thư PIN thứ hai nào được gửi.
        verify(emailService, times(1)).sendGuestSubscriptionPin(eq(email), anyString(), any(), any());
    }

    // ================================================================================ Cổng

    @Test
    void theSubscribeEndpointsSitBehindTheSameGateAsEverythingElse() throws Exception {
        Scene scene = newScene();
        ShareLink revoked = scene.share();
        revoked.setRevokedAt(LocalDateTime.now());
        shareLinkRepository.save(revoked);

        // requireShare, không phải resolveGate: một link đã thu hồi phải là lỗi thật, không phải
        // một màn hình trạng thái — cùng khuôn POST /identity của B4.
        mockMvc.perform(requestPin(scene, guestIp(), guestEmail()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1159));

        verify(emailService, never()).sendGuestSubscriptionPin(anyString(), anyString(), any(), any());
    }

    @Test
    void aVerifiedGuestWhoNeverSubscribedGetsAQuietNoneNotAnError() throws Exception {
        Scene scene = newScene();
        String email = guestEmail();
        String ip = guestIp();

        // Xin mã mà chưa từng bấm quyết định nào ⇒ không có đăng ký chờ nào để đóng dấu.
        mockMvc.perform(requestPin(scene, ip, email)).andExpect(status().isOk());

        mockMvc.perform(verifyPin(scene, ip, email, capturePin(email)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("NONE"))
                .andExpect(jsonPath("$.data.affected").value(0));

        assertFalse(subscriptionRepository.findByEmailAndAssetId(email, scene.asset().getId()).isPresent());
    }

    // ================================================================================ OC F1 (BG6)

    /**
     * OC F1 (BG6): cả hai thư tới guest trên {@code /r/} — mã PIN và "có bản mới" — mang thương hiệu của agency sở
     * hữu LINK (qua workspace của link/asset), và trước mốc thu phí thì được giấu dấu HustlyTasker (D-OC-2).
     */
    @Test
    void bothGuestMailsCarryTheBrandOfTheAgencyThatOwnsTheLink() throws Exception {
        Scene scene = newScene();
        String agencyName = profileRepository.findById(scene.workspace().getProfileId()).orElseThrow().getName();
        MailBrand expected = new MailBrand(agencyName, true);
        String email = guestEmail();

        mockMvc.perform(decision(scene, guestIp(), email, GuestDecision.APPROVE)).andExpect(status().isOk());
        verify(emailService).sendGuestSubscriptionPin(eq(email), anyString(), any(), eq(expected));

        mockMvc.perform(verifyPin(scene, guestIp(), email, capturePin(email))).andExpect(status().isOk());
        guestSubscriptionService.notifyGuestsOfAsset(scene.asset().getId(), scene.share().getSlug());
        verify(emailService).sendGuestAssetReadyEmail(eq(email), anyString(), anyString(), anyString(), eq(expected));
    }
}
