package xyz.hustlytasker.review;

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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F06 F3 — N request cùng {@code complete} một phiên upload thì đúng MỘT cái thắng.
 *
 * <p>Không phải kịch bản viễn tưởng: trình duyệt retry khi mạng chập chờn, người dùng bấm hai lần,
 * hoặc hai tab cùng mở. Nếu cả hai đều đi qua, {@code driveCompletion} chạy hai lần và version có thể
 * bị đẩy sang PROCESSING hai lượt, sinh hai asset trên Mux cho cùng một file — tức là trả tiền encode
 * hai lần cho một video.
 *
 * <p>Chốt chặn là {@code casClaimUploaded}: điều kiện "đang ở UPLOADING" nằm trong chính câu
 * {@code WHERE}, nên DB là trọng tài, không phải một câu {@code if} trong Java. Cùng khuôn
 * {@code TaskMarketplaceClaimRaceIntegrationTest} của F05.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewCompleteRaceIntegrationTest {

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
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private FakeR2Storage fakeR2Storage;

    @Test
    void exactlyOneOfManySimultaneousCompletesSucceeds() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("F3Profile_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("F3Workspace_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        User editor = userRepository.save(User.builder()
                .username("f3_editor_" + UUID.randomUUID()).email("f3@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        // Editor scope: an editor can't upload at the workspace root; the race is role-agnostic, so the uploader is an
        // ADMIN.
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        String bearer = "Bearer " + jwtUtil.generateAccessToken(
                editor.getId(), editor.getRole().name(), editor.getSessionVersion());

        MvcResult initiated = mockMvc.perform(post("/api/v1/review/uploads/initiate")
                        .with(csrf())
                        .header("Authorization", bearer)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", workspace.getId(),
                                "fileName", "race.png",
                                "mimeType", "image/png",
                                // AF A1.1: complete so kích thước thật với số khai — khai đúng số byte sẽ PUT lên R2 giả.
                                "sizeBytes", 32L))))
                .andExpect(status().isCreated()).andReturn();
        JsonNode data = objectMapper.readTree(initiated.getResponse().getContentAsString()).path("data");
        String versionId = data.path("versionId").asString();

        // IMAGE để luồng dừng ngay ở READY, không kéo theo Mux — test này chỉ nói về cuộc đua.
        byte[] png = new byte[32];
        png[0] = (byte) 0x89; png[1] = 0x50; png[2] = 0x4E; png[3] = 0x47;
        fakeR2Storage.putForTest(versionRepository.findById(versionId).orElseThrow().getR2Key(), png, "image/png");

        int concurrency = 5;
        String url = "/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete";
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch startingGate = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = IntStream.range(0, concurrency)
                    .mapToObj(i -> pool.submit(() -> {
                        startingGate.await();
                        return mockMvc.perform(post(url)
                                        .with(csrf())
                                        .header("Authorization", bearer)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"parts\":[]}"))
                                .andReturn().getResponse().getStatus();
                    }))
                    .toList();

            startingGate.countDown();

            List<Integer> statuses = futures.stream().map(future -> {
                try {
                    return future.get(30, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }).toList();

            assertEquals(1, statuses.stream().filter(s -> s == 200).count(),
                    () -> "kỳ vọng đúng 1 request thắng, thực tế: " + statuses);
            assertEquals(concurrency - 1, statuses.stream().filter(s -> s == 409).count(),
                    () -> "mọi request thua phải nhận 409, thực tế: " + statuses);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(ReviewPipelineStatus.READY,
                versionRepository.findById(versionId).orElseThrow().getPipelineStatus());
    }
}
