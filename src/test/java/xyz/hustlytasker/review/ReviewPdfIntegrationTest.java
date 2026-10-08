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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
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

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-E07 against real Postgres: a PDF is a review version of its own kind — sniffed, ready on upload, viewable by the
 * team — and its comments carry the page they are on (with the drawing), never a timecode.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewPdfIntegrationTest {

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
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private FakeR2Storage fakeR2Storage;

    @BeforeEach
    void resetFakes() {
        fakeR2Storage.reset();
    }

    private static final byte[] PDF = "%PDF-1.7\n%âãÏÓ\n1 0 obj<<>>endobj\n".getBytes(StandardCharsets.ISO_8859_1);

    private String auth(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private record Scene(Workspace workspace, User editor, Task task) {
    }

    private Scene scene() {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        String username = "ed_" + UUID.randomUUID();
        User editor = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(editor.getId()).workspaceId(ws.getId())
                .role(WorkspaceRole.MEMBER).build());
        Task task = taskRepository.save(Task.builder().title("Brief_" + UUID.randomUUID())
                .status(TaskStatusCatalog.IN_PROGRESS).workspaceId(ws.getId()).assigneeId(editor.getId())
                .value(BigDecimal.ZERO).build());
        return new Scene(ws, editor, task);
    }

    /** initiate (task-upload) → PUT to the fake R2 → complete. Returns the version id. */
    private String upload(Scene s, String fileName, byte[] bytes) throws Exception {
        MvcResult initiated = mockMvc.perform(post("/api/v1/review/task-upload/initiate").with(csrf())
                        .header("Authorization", auth(s.editor()))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", s.workspace().getId(), "taskId", s.task().getId(),
                                "fileName", fileName, "mimeType", "application/pdf", "sizeBytes", (long) bytes.length))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode data = objectMapper.readTree(initiated.getResponse().getContentAsString()).path("data");
        String versionId = data.path("versionId").asString();
        fakeR2Storage.putForTest(versionRepository.findById(versionId).orElseThrow().getR2Key(), bytes, "application/pdf");
        mockMvc.perform(post("/api/v1/review/uploads/" + data.path("uploadSessionId").asString() + "/complete")
                .with(csrf()).header("Authorization", auth(s.editor()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"parts\":[]}"));
        return versionId;
    }

    private org.springframework.test.web.servlet.ResultActions comment(Scene s, String versionId, Map<String, Object> body)
            throws Exception {
        return mockMvc.perform(post("/api/v1/review/versions/" + versionId + "/comments").with(csrf())
                .header("Authorization", auth(s.editor())).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    @Test
    void aPdfIsReadyOnUploadAndCommentedPageByPage() throws Exception {
        Scene s = scene();
        String versionId = upload(s, "campaign-brief.pdf", PDF);

        ReviewVersion version = versionRepository.findById(versionId).orElseThrow();
        assertEquals(ReviewMediaKind.PDF, version.getMediaKind());
        assertEquals(ReviewPipelineStatus.READY, version.getPipelineStatus());
        mockMvc.perform(get("/api/v1/review/versions/" + versionId + "/view-url").header("Authorization", auth(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mimeType").value("application/pdf"))
                .andExpect(jsonPath("$.data.url").isNotEmpty());

        // A comment with its drawing on page 1: both come back as written.
        Map<String, Object> drawing = Map.of("strokes", List.of(Map.of("tool", "rect",
                "points", List.of(List.of(0.1, 0.4), List.of(0.9, 0.5)))));
        Map<String, Object> onPage = new HashMap<>();
        onPage.put("body", "Approved logo and product information");
        onPage.put("pageNumber", 1);
        onPage.put("annotation", drawing);
        comment(s, versionId, onPage)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.pageNumber").value(1))
                .andExpect(jsonPath("$.data.timecodeMs").doesNotExist())
                .andExpect(jsonPath("$.data.annotation.strokes[0].tool").value("rect"));
        mockMvc.perform(get("/api/v1/review/versions/" + versionId + "/comments").header("Authorization", auth(s.editor())))
                .andExpect(jsonPath("$.data[0].pageNumber").value(1));

        // A document has no timeline; a page starts at 1.
        comment(s, versionId, Map.of("body", "at 0:12?", "timecodeMs", 12000))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1401));
        comment(s, versionId, Map.of("body", "page zero", "pageNumber", 0))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1401));
        // A comment on the whole document (no page) is fine.
        comment(s, versionId, Map.of("body", "Overall: tighten the copy")).andExpect(status().isCreated());
    }

    @Test
    void aFileDeclaredPdfThatIsNotOneIsRejected() throws Exception {
        Scene s = scene();
        String versionId = upload(s, "fake.pdf", "<html><script>alert(1)</script>".getBytes(StandardCharsets.UTF_8));
        assertEquals(ReviewPipelineStatus.FAILED, versionRepository.findById(versionId).orElseThrow().getPipelineStatus());
    }
}
