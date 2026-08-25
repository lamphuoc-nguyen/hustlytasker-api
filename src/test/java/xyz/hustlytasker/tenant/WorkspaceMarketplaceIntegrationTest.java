package xyz.hustlytasker.tenant;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.tenant.entity.*;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// F05 Giai đoạn B: GET/PATCH /workspaces/{id}/marketplace (module tenant). B2 chốt dùng giá trị đích
// tường minh {open}, không phải toggle mù !cũ — test explicitValueIsIdempotent chứng minh đúng quyết
// định đó thay vì diagram legacy.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
public class WorkspaceMarketplaceIntegrationTest {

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

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtUtil jwtUtil;

    @Autowired
    private ProfileRepository profileRepository;

    @Autowired
    private WorkspaceRepository workspaceRepository;

    @Autowired
    private WorkspaceMemberRepository workspaceMemberRepository;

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

    private User newUser(String username) {
        return userRepository.save(User.builder()
                .username(username)
                .email(username + "@example.com")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build());
    }

    private Workspace newActiveWorkspace(String name, boolean marketplaceOpen) {
        Profile profile = profileRepository.save(Profile.builder().name(name + "Profile").build());
        return workspaceRepository.save(Workspace.builder()
                .name(name).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE)
                .marketplaceOpen(marketplaceOpen)
                .build());
    }

    // B1: bất kỳ thành viên nào (MEMBER+) cũng xem được trạng thái chợ.
    @Test
    void getMarketplaceStatus_asMember_returnsCurrentValue() throws Exception {
        User member = newUser("b1_member_" + UUID.randomUUID());
        Workspace workspace = newActiveWorkspace("B1Ws", true);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(member.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());

        mockMvc.perform(get("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.marketplaceOpen").value(true));
    }

    // B1: người không phải thành viên bị chặn giống getMembers (generic 403).
    @Test
    void getMarketplaceStatus_nonMember_returnsForbidden() throws Exception {
        User outsider = newUser("b1_outsider_" + UUID.randomUUID());
        Workspace workspace = newActiveWorkspace("B1bWs", true);

        mockMvc.perform(get("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden());
    }

    // B1 "Thêm ngoài diagram": workspace trong thùng rác không được "báo cáo" trạng thái chợ, đúng
    // lỗ hổng F04-8 áp dụng ngược cho B1.
    @Test
    void getMarketplaceStatus_softDeletedWorkspace_isRejected() throws Exception {
        User owner = newUser("b1c_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("B1cProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("B1cWs").profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .marketplaceOpen(true)
                .build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(get("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1109));
    }

    // B2: ADMIN ghi giá trị đích tường minh.
    @Test
    void toggleMarketplace_asAdmin_setsExplicitValue() throws Exception {
        User admin = newUser("b2_admin_" + UUID.randomUUID());
        Workspace workspace = newActiveWorkspace("B2Ws", true);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content("{\"open\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.marketplaceOpen").value(false));

        Workspace persisted = workspaceRepository.findById(workspace.getId()).orElseThrow();
        assertEquals(Boolean.FALSE, persisted.getMarketplaceOpen());
    }

    // B2 quyết định (2026-08-19): body là giá trị đích, KHÔNG phải toggle mù !cũ — gọi cùng {open:false}
    // hai lần liên tiếp phải ra CÙNG kết quả false cả hai lần; toggle mù thì lần 2 sẽ bật lại true.
    @Test
    void toggleMarketplace_explicitValueIsIdempotent_notBlindToggle() throws Exception {
        User admin = newUser("b2b_admin_" + UUID.randomUUID());
        Workspace workspace = newActiveWorkspace("B2bWs", true);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                            .with(csrf())
                            .header("Authorization", bearerFor(admin))
                            .contentType("application/json")
                            .content("{\"open\":false}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.marketplaceOpen").value(false));
        }
    }

    // B2: MEMBER role không được đóng/mở chợ -> generic 403, giá trị không đổi.
    @Test
    void toggleMarketplace_asMember_returnsForbidden() throws Exception {
        User member = newUser("b2c_member_" + UUID.randomUUID());
        Workspace workspace = newActiveWorkspace("B2cWs", true);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(member.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                        .with(csrf())
                        .header("Authorization", bearerFor(member))
                        .contentType("application/json")
                        .content("{\"open\":false}"))
                .andExpect(status().isForbidden());

        Workspace unchanged = workspaceRepository.findById(workspace.getId()).orElseThrow();
        assertEquals(Boolean.TRUE, unchanged.getMarketplaceOpen());
    }

    // B2 "Thêm ngoài diagram" (lỗ hổng F04-8 áp dụng): workspace trong thùng rác không được đổi trạng
    // thái chợ dù caller có role ADMIN thật trên workspace đó.
    @Test
    void toggleMarketplace_softDeletedWorkspace_isRejected() throws Exception {
        User admin = newUser("b2d_admin_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("B2dProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("B2dWs").profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .marketplaceOpen(true)
                .build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content("{\"open\":false}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1109));
    }

    // B3: dòng audit phải mang cả giá trị CŨ lẫn MỚI — thiếu giá trị cũ thì không trả lời được
    // "ai tắt chợ lúc nào".
    @Test
    void toggleMarketplace_writesAuditLineWithOldAndNewValue() throws Exception {
        User admin = newUser("b3_admin_" + UUID.randomUUID());
        Workspace workspace = newActiveWorkspace("B3Ws", true);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content("{\"open\":false}"))
                .andExpect(status().isOk());

        String audit = auditLines();
        assertTrue(audit.contains("event=MARKETPLACE_TOGGLE"), audit);
        assertTrue(audit.contains("userId=" + admin.getId()), audit);
        assertTrue(audit.contains("workspaceId=" + workspace.getId()), audit);
        assertTrue(audit.contains("oldValue=true"), audit);
        assertTrue(audit.contains("newValue=false"), audit);
    }

    // A7: chống admin spam bật/tắt chợ — trần 20/giờ THEO WORKSPACE (không phải theo user).
    @Test
    void toggleMarketplace_exceedsRateLimit_returnsTooManyRequests() throws Exception {
        User admin = newUser("a7_admin_" + UUID.randomUUID());
        Workspace workspace = newActiveWorkspace("A7Ws", true);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        for (int i = 0; i < 20; i++) {
            boolean open = i % 2 == 0;
            mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                            .with(csrf())
                            .header("Authorization", bearerFor(admin))
                            .contentType("application/json")
                            .content("{\"open\":" + open + "}"))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content("{\"open\":true}"))
                .andExpect(status().isTooManyRequests());
    }

    // G6 (F5): B1 - real-but-foreign workspaceId vs. random UUID -> byte-identical generic response.
    @Test
    void getMarketplaceStatus_foreignWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("g6_b1_intruder_" + UUID.randomUUID());
        User owner = newUser("g6_b1_owner_" + UUID.randomUUID());
        Workspace workspace = newActiveWorkspace("G6B1Ws", true);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        var realResult = mockMvc.perform(get("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(get("/api/v1/workspaces/" + UUID.randomUUID() + "/marketplace")
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        assertEquals(realResult.getResponse().getContentAsString(), randomResult.getResponse().getContentAsString());
    }

    // G6 (F5): B2 - real-but-foreign workspaceId vs. random UUID -> byte-identical generic response.
    @Test
    void toggleMarketplace_foreignWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("g6_b2_intruder_" + UUID.randomUUID());
        User owner = newUser("g6_b2_owner_" + UUID.randomUUID());
        Workspace workspace = newActiveWorkspace("G6B2Ws", true);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        var realResult = mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/marketplace")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder))
                        .contentType("application/json")
                        .content("{\"open\":false}"))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(patch("/api/v1/workspaces/" + UUID.randomUUID() + "/marketplace")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder))
                        .contentType("application/json")
                        .content("{\"open\":false}"))
                .andExpect(status().isForbidden())
                .andReturn();

        assertEquals(realResult.getResponse().getContentAsString(), randomResult.getResponse().getContentAsString());
    }
}
