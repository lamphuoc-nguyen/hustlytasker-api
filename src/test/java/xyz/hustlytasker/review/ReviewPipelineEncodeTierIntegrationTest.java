package xyz.hustlytasker.review;

import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.media.FakeMuxService;
import xyz.hustlytasker.review.media.MuxEncodeProfile;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.ReviewPipelineService;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * BG3 — {@code dispatchToMux} chọn profile encode theo GÓI HIỆU LỰC của profile sở hữu workspace (D-BG-1): Scale mở
 * {@code 2160p}, Agency giữ {@code 1080p}, không gói ⇒ {@link MuxEncodeProfile#DEFAULT}, và H24 (hạ gói nhưng kỳ cao còn
 * hiệu lực) vẫn theo gói giữ lại. {@code BILLING_ENFORCEMENT_START} cố ý để TRỐNG ở đây: chất lượng là cần gạt chi phí của ta,
 * không phải khoá đối với khách, nên phải chạy cả trước mốc thu phí.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewPipelineEncodeTierIntegrationTest {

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
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private PlanSubscriptionRepository subscriptionRepository;
    @Autowired private PlanSubscriptionMemberRepository subscriptionMemberRepository;
    @Autowired private BillingProperties billingProperties;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewPipelineService pipelineService;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private FakeMuxService fakeMuxService;

    @BeforeEach
    void setUp() {
        fakeR2Storage.reset();
        fakeMuxService.reset();
        billingProperties.setEnforcementStart("");
    }

    @Test
    void scaleWorkspaceAsksMuxForFourK() throws Exception {
        Workspace ws = workspaceOf(newProfile());
        subscribe(ws.getProfileId(), PlanCode.SCALE, null, null);

        assertEquals(MuxEncodeProfile.UHD_4K, dispatch(ws));
    }

    @Test
    void agencyWorkspaceStaysAtTenEighty() throws Exception {
        Workspace ws = workspaceOf(newProfile());
        subscribe(ws.getProfileId(), PlanCode.AGENCY, null, null);

        assertEquals(MuxEncodeProfile.DEFAULT, dispatch(ws));
    }

    @Test
    void workspaceWithoutAnyPlanGetsTodaysDefault() throws Exception {
        // BG-2: trước mốc thu phí phần lớn profile chưa có PlanSubscription — hoá đơn Mux của họ không được đổi.
        Workspace ws = workspaceOf(newProfile());

        assertEquals(MuxEncodeProfile.DEFAULT, dispatch(ws));
    }

    @Test
    void downgradedScaleKeepsFourKUntilThePaidPeriodEnds() throws Exception {
        // H24: planCode đi theo Paddle ngay (AGENCY) nhưng retainedPlanCode = SCALE tới effectivePlanFrom.
        Workspace ws = workspaceOf(newProfile());
        subscribe(ws.getProfileId(), PlanCode.AGENCY, PlanCode.SCALE, LocalDateTime.now().plusDays(10));

        assertEquals(MuxEncodeProfile.UHD_4K, dispatch(ws));
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    /** Đưa một version tới đúng cửa Mux (PROCESSING, có bytes mp4 trên R2 giả), gọi dispatch, trả về profile fake đã nhận. */
    private MuxEncodeProfile dispatch(Workspace ws) throws Exception {
        User editor = newUser("tier");
        // Editor scope: an editor (MEMBER) can't upload at the workspace root; this upload mechanic is role-agnostic,
        // so the uploader is a workspace ADMIN.
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());

        MvcResult result = mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(
                                editor.getId(), editor.getRole().name(), editor.getSessionVersion()))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", ws.getId(),
                                "fileName", "clip.mp4",
                                "mimeType", "video/mp4",
                                "sizeBytes", 4L * 1024 * 1024))))
                .andExpect(status().isCreated())
                .andReturn();
        String versionId = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("versionId").asString();

        assertEquals(1, versionRepository.casClaimUploaded(versionId));
        assertEquals(1, versionRepository.casStartProcessing(versionId, LocalDateTime.now()));
        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        fakeR2Storage.putForTest(version.getR2Key(), mp4Head(), "video/mp4");

        pipelineService.dispatchToMux(versionId);

        ReviewVersion after = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewPipelineStatus.PROCESSING, after.getPipelineStatus());
        assertNotNull(after.getMuxAssetId(), "dispatch phải tạo asset trên fake");
        return fakeMuxService.requireAsset(after.getMuxAssetId()).profile();
    }

    /** ISO-BMFF: 'ftyp' ở offset 4 — đủ để qua {@code MagicByteSniffer}. */
    private static byte[] mp4Head() {
        byte[] head = new byte[64];
        byte[] ftyp = "ftypisom".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(ftyp, 0, head, 4, ftyp.length);
        return head;
    }

    private void subscribe(String profileId, PlanCode planCode, PlanCode retainedPlanCode, LocalDateTime effectivePlanFrom) {
        LocalDateTime now = LocalDateTime.now();
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(profileId).planCode(planCode).status(SubscriptionStatus.ACTIVE)
                .billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(now.minusDays(5)).currentPeriodEnd(now.plusDays(25))
                .retainedPlanCode(retainedPlanCode).effectivePlanFrom(effectivePlanFrom)
                .build());
        subscriptionMemberRepository.save(PlanSubscriptionMember.builder()
                .subscriptionId(s.getId()).profileId(profileId).addedAt(now).build());
    }

    private Profile newProfile() {
        return profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
    }

    private Workspace workspaceOf(Profile profile) {
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }
}
