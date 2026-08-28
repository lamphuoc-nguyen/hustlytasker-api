package xyz.hustlytasker.portal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F09 Giai đoạn C, cụm 2/3 (msg#14-33) — khách duyệt / yêu cầu chỉnh sửa qua HTTP thật.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PortalDecisionIntegrationTest {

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
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private JdbcTemplate jdbc;

    private static final String BASE = "/api/v1/portal/share/";

    private static String isolatedIp() {
        return "203.0.113." + (1 + new java.util.Random().nextInt(250));
    }

    private Integer newClient(String profileId) {
        return jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', now()) RETURNING id",
                Integer.class, "C_" + UUID.randomUUID(), profileId);
    }

    private String newLink(Integer clientId, String profileId, boolean canApprove) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId).profileId(profileId)
                .canApprove(canApprove)
                .createdAt(LocalDateTime.now()).build());
        return raw;
    }

    private Task newTask(String workspaceId, Integer clientId, String status, String clientReview, boolean archived) {
        return taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID())
                .status(status)
                .clientReview(clientReview)
                .isArchived(archived)
                .workspaceId(workspaceId)
                .clientId(clientId)
                .build());
    }

    private record Fixture(Profile profile, Workspace workspace, Integer client, String token) {
    }

    private Fixture newFixture() {
        return newFixture(true);
    }

    private Fixture newFixture(boolean canApprove) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        String token = newLink(client, profile.getId(), canApprove);
        return new Fixture(profile, ws, client, token);
    }

    // ---- Approve --------------------------------------------------------------------------------

    @Test
    void approvingAReviewA5TaskFlipsStatusAndClientReviewAtomically() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.REVIEW_A5, null, false);

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/approve")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk());

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.COMPLETED, reloaded.getStatus());
        assertEquals("APPROVED", reloaded.getClientReview());
        assertEquals(task.getVersion() + 1, reloaded.getVersion());
    }

    @Test
    void approvingATaskAlreadyCompletedIsRejectedAsAlreadyApproved() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.COMPLETED, null, false);

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/approve")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1174));
    }

    @Test
    void approvingATaskStillInAnInternalPhaseIsRejectedAsNotAwaitingReview() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.REVIEW_A3, null, false);

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/approve")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1175));
    }

    @Test
    void approvingATaskOutsideScopeReturnsTheSameUniformErrorAsABadToken() throws Exception {
        Fixture f = newFixture();
        // Task thuộc client KHÁC trong cùng profile — vẫn phải ngoài phạm vi của link.
        Integer otherClient = newClient(f.profile().getId());
        Task foreign = newTask(f.workspace().getId(), otherClient, TaskStatusCatalog.REVIEW_A5, null, false);

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + foreign.getId() + "/approve")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    @Test
    void aLinkWithCanApproveFalseClosesBothApproveAndRequestChanges() throws Exception {
        Fixture f = newFixture(false);
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.REVIEW_A5, null, false);

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/approve")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/request-changes")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"feedback\":\"sửa lại phần đầu\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    /** Atomic backstop, cùng khuôn F05-F3: gọi thẳng CAS với version cũ để chứng minh 0 dòng, không cần
     * dựng race hai luồng thật. */
    @Test
    void theApproveCasRejectsAStaleVersionEvenWhenEveryOtherGuardWouldPass() {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.REVIEW_A5, null, false);

        int updated = taskRepository.casApproveByClient(
                task.getId(), TaskStatusCatalog.COMPLETED, "APPROVED",
                task.getVersion() + 99, TaskStatusCatalog.REVIEW_A5);

        assertEquals(0, updated);
    }

    // ---- Request changes --------------------------------------------------------------------------

    @Test
    void requestingChangesSetsRevisionAndStoresSanitizedFeedback() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.REVIEW_A5, null, false);

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/request-changes")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"feedback\":\"<b>sửa</b> phần mở đầu\"}"))
                .andExpect(status().isOk());

        Task reloaded = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVISION, reloaded.getStatus());
        assertEquals("CHANGES", reloaded.getClientReview());
        // HTML phải được escape trước khi ghi DB (PortalTextSanitizer), không phải strip.
        assertEquals("&lt;b&gt;sửa&lt;/b&gt; phần mở đầu", reloaded.getClientFeedback());
    }

    @Test
    void feedbackThatIsOnlyControlCharactersIsRejectedAfterSanitizeEvenThoughNotBlankRaw() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.REVIEW_A5, null, false);

        // " " không phải whitespace theo Character.isWhitespace nên @NotBlank cho qua — nhưng
        // sanitizeClientText coi nó là ký tự điều khiển và xoá sạch, còn lại chuỗi rỗng.
        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/request-changes")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"feedback\":\"\\u0000\\u0000\\u0000\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1176));
    }

    @Test
    void requestingChangesOnAnAlreadyApprovedTaskIsRejected() throws Exception {
        Fixture f = newFixture();
        Task task = newTask(f.workspace().getId(), f.client(), TaskStatusCatalog.COMPLETED, "APPROVED", false);

        mockMvc.perform(post(BASE + f.token() + "/tasks/" + task.getId() + "/request-changes")
                        .header("X-Forwarded-For", isolatedIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"feedback\":\"sửa lại\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1174));
    }
}
