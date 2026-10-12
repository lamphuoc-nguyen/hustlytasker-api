package xyz.hustlytasker.integration;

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
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.integration.scan.CloudScanner;
import xyz.hustlytasker.integration.scan.FakeCloudScanner;
import xyz.hustlytasker.task.repository.TaskRepository;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P2 Giai đoạn C/D — đường đi <b>link → cây file → task thật trong DB</b>, qua HTTP.
 *
 * <h2>Mệnh đề trung tâm: endpoint này TỪNG báo thành công cho một việc chưa hề xảy ra</h2>
 * Bản cũ gọi {@code createTaskBatch} với {@code rows = new ArrayList<>()} và trả
 * {@code ResponseEntity<Void>} — tức {@code 200}, thân rỗng, <b>0 task</b>, ở mọi lượt gọi. Không
 * test nào đỏ vì test duy nhất của P2 chỉ {@code verify(taskService).createTaskBatch(...)} — nó
 * khẳng định rằng hàm ĐƯỢC GỌI, không khẳng định gì về thứ được truyền vào.
 *
 * <p>Class này đếm <b>hàng trong bảng {@code Task}</b>. Đó là khác biệt: một lô rỗng vẫn "gọi
 * createTaskBatch", nhưng không tạo ra hàng nào.
 *
 * <h2>Chạy trên {@code FakeCloudScanner}</h2>
 * Toàn suite chạy ở profile {@code local}, nơi {@code app.integration.mock=true} (cùng khuôn
 * {@code REVIEW_MOCK} của F06). Cây file là <b>tiền định</b> nên test khẳng định trên đúng tên file
 * — một adapter giả ngẫu nhiên sẽ buộc test phải khẳng định mơ hồ, và khẳng định mơ hồ không bao
 * giờ đỏ khi pipeline hỏng.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class IntegrationScanIntegrationTest {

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
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private CloudScanner cloudScanner;

    private Workspace newWorkspace(String prefix) {
        Profile profile = profileRepository.save(
                Profile.builder().name(prefix + "_profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name(prefix + "_ws_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(9).cycleYear(2026).build());
    }

    private User newMember(Workspace ws, String prefix, WorkspaceRole role) {
        User user = userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private String scanPath(Workspace ws) {
        return "/api/v1/workspaces/" + ws.getId() + "/integrations/scan";
    }

    private String body(String link) {
        return "{\"cloudLink\":\"" + link + "\"}";
    }

    /** Ghim cấu hình: suite phải chạy trên adapter giả, không phải nhánh 501. */
    @Test
    void theSuiteRunsAgainstTheFakeScanner_notTheUnimplementedRealOne() {
        assertInstanceOf(FakeCloudScanner.class, cloudScanner,
                "profile local phải cho app.integration.mock=true; xem application-local.yml");
    }

    /**
     * ⚠️ Đây là test mà bản cũ KHÔNG THỂ pass: nó đếm hàng {@code Task} thật, còn bản cũ luôn gửi
     * lô rỗng nên số hàng luôn là 0 dù endpoint trả 200.
     */
    @Test
    void scan_withAGoogleDriveLink_actuallyCreatesOneTaskPerScannedFile() throws Exception {
        Workspace ws = newWorkspace("scan_ok");
        User member = newMember(ws, "member", WorkspaceRole.ADMIN);
        long before = taskRepository.count();

        mockMvc.perform(post(scanPath(ws))
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("https://drive.google.com/drive/folders/abc123")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("google"))
                .andExpect(jsonPath("$.filesFound").value(3))
                .andExpect(jsonPath("$.tasksQueued").value(3));

        assertEquals(before + 3, taskRepository.count(), "phải có 3 hàng Task MỚI, không phải chỉ một lời hứa");

        List<String> titles = taskRepository.findAll().stream().map(t -> t.getTitle()).toList();
        assertTrue(titles.contains("shot_001.mp4"), titles.toString());
        assertTrue(titles.contains("brief.pdf"), titles.toString());
        // QA VQ-16, catalogue [ADD-11] a: every scanned task is managed by the admin who ran the scan.
        List<String> managers = taskRepository.findAll().stream().filter(t -> ws.getId().equals(t.getWorkspaceId()))
                .map(t -> t.getManagerId()).toList();
        assertEquals(List.of(member.getId(), member.getId(), member.getId()), managers);
    }

    @Test
    void scan_withADropboxLink_isRecognisedAsItsOwnProvider() throws Exception {
        Workspace ws = newWorkspace("scan_dbx");
        User member = newMember(ws, "member", WorkspaceRole.ADMIN);

        mockMvc.perform(post(scanPath(ws))
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("https://www.dropbox.com/scl/fo/abc123")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("dropbox"));
    }

    /** Link lạ ⇒ 400 · 1257, và KHÔNG task nào được tạo. Bản cũ trả 200. */
    @Test
    void scan_withAnUnrecognisedLink_isRejectedAndCreatesNothing() throws Exception {
        Workspace ws = newWorkspace("scan_bad");
        User member = newMember(ws, "member", WorkspaceRole.ADMIN);
        long before = taskRepository.count();

        mockMvc.perform(post(scanPath(ws))
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("https://example.com/khong-phai-cloud")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1257));

        assertEquals(before, taskRepository.count());
    }

    /** Người không thuộc workspace ⇒ dừng ở guard, không tiêu quota, không tạo gì. */
    @Test
    void scan_byANonMember_isRejectedByTheWorkspaceGuard() throws Exception {
        Workspace victimWs = newWorkspace("scan_victim");
        Workspace otherWs = newWorkspace("scan_other");
        User outsider = newMember(otherWs, "outsider", WorkspaceRole.ADMIN);
        long before = taskRepository.count();

        mockMvc.perform(post(scanPath(victimWs))
                        .with(csrf()).header("Authorization", bearerFor(outsider))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("https://drive.google.com/drive/folders/abc123")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));

        assertEquals(before, taskRepository.count());
    }

    /**
     * Trần 10 lượt / 60 giây / user (Giai đoạn C). Ô checklist tương ứng từng đánh {@code [x]} trong
     * khi {@code checkRateLimit} là một method <b>thân rỗng</b>.
     */
    @Test
    void scan_elevenTimesInAMinute_isRateLimitedOnTheEleventh() throws Exception {
        Workspace ws = newWorkspace("scan_rl");
        User member = newMember(ws, "member", WorkspaceRole.ADMIN);
        String link = body("https://drive.google.com/drive/folders/rl");

        for (int i = 1; i <= 10; i++) {
            mockMvc.perform(post(scanPath(ws))
                            .with(csrf()).header("Authorization", bearerFor(member))
                            .contentType(MediaType.APPLICATION_JSON).content(link))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(post(scanPath(ws))
                        .with(csrf()).header("Authorization", bearerFor(member))
                        .contentType(MediaType.APPLICATION_JSON).content(link))
                .andExpect(status().isTooManyRequests());
    }

    /** Trần khoá theo USER: người thứ hai trong cùng workspace không bị lượt quét của người kia chặn. */
    @Test
    void theScanRateLimitIsKeyedPerUser_notPerWorkspace() throws Exception {
        Workspace ws = newWorkspace("scan_rl_two");
        User heavy = newMember(ws, "heavy", WorkspaceRole.ADMIN);
        User light = newMember(ws, "light", WorkspaceRole.ADMIN);
        String link = body("https://drive.google.com/drive/folders/rl2");

        for (int i = 1; i <= 10; i++) {
            mockMvc.perform(post(scanPath(ws)).with(csrf()).header("Authorization", bearerFor(heavy))
                    .contentType(MediaType.APPLICATION_JSON).content(link)).andExpect(status().isOk());
        }
        mockMvc.perform(post(scanPath(ws)).with(csrf()).header("Authorization", bearerFor(heavy))
                .contentType(MediaType.APPLICATION_JSON).content(link)).andExpect(status().isTooManyRequests());

        mockMvc.perform(post(scanPath(ws)).with(csrf()).header("Authorization", bearerFor(light))
                .contentType(MediaType.APPLICATION_JSON).content(link)).andExpect(status().isOk());
    }
}
