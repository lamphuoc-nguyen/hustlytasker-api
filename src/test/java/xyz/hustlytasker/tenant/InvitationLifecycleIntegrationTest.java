package xyz.hustlytasker.tenant;

import org.junit.jupiter.api.Test;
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
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// Giai đoạn F: F1 (lịch sử mọi lời mời của 1 Workspace) + F2 (đầy đủ state transition của
// InvitationStatus, và xác nhận không thể quay lại PENDING từ trạng thái cuối trừ re-invite).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
public class InvitationLifecycleIntegrationTest {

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

    @Autowired
    private WorkspaceInvitationRepository workspaceInvitationRepository;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix) {
        String suffix = UUID.randomUUID().toString();
        return userRepository.save(User.builder()
                .username(prefix + "_" + suffix)
                .email(prefix + "_" + suffix + "@example.com")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build());
    }

    private Workspace newActiveWorkspace(String name, String profileId) {
        return workspaceRepository.save(Workspace.builder().name(name).profileId(profileId).status(WorkspaceStatus.ACTIVE).build());
    }

    private String inviteBody(String usernameOrEmail, String role) {
        return "{\"usernameOrEmail\":\"" + usernameOrEmail + "\",\"role\":\"" + role + "\"}";
    }

    private String invite(User admin, User target, Workspace workspace) throws Exception {
        var result = mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isOk())
                .andReturn();
        return result.getResponse().getContentAsString().split("\"invitationId\":\"")[1].split("\"")[0];
    }

    // ---------- F1: history endpoint ----------

    // F1: ADMIN sees every invitation regardless of status, newest first.
    @Test
    void getInvitationHistory_asAdmin_returnsAllStatusesNewestFirst() throws Exception {
        User admin = newUser("f1_admin");
        User target1 = newUser("f1_target1");
        User target2 = newUser("f1_target2");
        Profile profile = profileRepository.save(Profile.builder().name("F1Profile").build());
        Workspace workspace = newActiveWorkspace("F1Ws", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        String firstInvitationId = invite(admin, target1, workspace);
        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations/" + firstInvitationId + "/revoke")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());
        invite(admin, target2, workspace);

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/" + workspace.getId() + "/invitations")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                // Newest first: the second invite (target2, still PENDING) comes before the revoked one.
                .andExpect(jsonPath("$.data[0].invitedUserId").value(target2.getId()))
                .andExpect(jsonPath("$.data[0].status").value("PENDING"))
                .andExpect(jsonPath("$.data[1].invitedUserId").value(target1.getId()))
                .andExpect(jsonPath("$.data[1].status").value("REVOKED"));
    }

    // F1: status query param filters to only that status.
    @Test
    void getInvitationHistory_filterByStatus_returnsOnlyMatching() throws Exception {
        User admin = newUser("f1b_admin");
        User target1 = newUser("f1b_target1");
        User target2 = newUser("f1b_target2");
        Profile profile = profileRepository.save(Profile.builder().name("F1bProfile").build());
        Workspace workspace = newActiveWorkspace("F1bWs", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        String firstInvitationId = invite(admin, target1, workspace);
        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations/" + firstInvitationId + "/revoke")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());
        invite(admin, target2, workspace);

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/" + workspace.getId() + "/invitations")
                        .queryParam("status", "PENDING")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].invitedUserId").value(target2.getId()));
    }

    // F1 + D6-style guard: a plain MEMBER (below ADMIN) cannot view invitation history -> generic 403.
    @Test
    void getInvitationHistory_belowAdmin_returnsForbidden() throws Exception {
        User member = newUser("f1c_member");
        Profile profile = profileRepository.save(Profile.builder().name("F1cProfile").build());
        Workspace workspace = newActiveWorkspace("F1cWs", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(member.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/" + workspace.getId() + "/invitations")
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    // G6: F1 - real-but-foreign workspaceId vs. random UUID -> byte-identical generic response.
    @Test
    void getInvitationHistory_foreignWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("g6_f1_intruder");
        User owner = newUser("g6_f1_owner");
        Profile profile = profileRepository.save(Profile.builder().name("G6F1Profile").build());
        Workspace workspace = newActiveWorkspace("G6F1Ws", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        var realResult = mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/" + workspace.getId() + "/invitations")
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/" + UUID.randomUUID() + "/invitations")
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        assertEquals(realResult.getResponse().getContentAsString(), randomResult.getResponse().getContentAsString());
    }

    // ---------- F2: full state transitions ----------

    // F2: PENDING -> ACCEPTED is a terminal state that does NOT revert to PENDING even via re-invite —
    // inviting an already-accepted (now-member) target again hits WORKSPACE_ALREADY_MEMBER, no new
    // invitation row is created and the original invitation stays ACCEPTED.
    @Test
    void invitation_acceptedTarget_reinviteIsRejectedAsAlreadyMemberNotNewInvitation() throws Exception {
        User admin = newUser("f2a_admin");
        User target = newUser("f2a_target");
        Profile profile = profileRepository.save(Profile.builder().name("F2aProfile").build());
        Workspace workspace = newActiveWorkspace("F2aWs", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        String invitationId = invite(admin, target, workspace);
        mockMvc.perform(post("/api/v1/invitations/" + invitationId + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());

        long invitationCountBefore = workspaceInvitationRepository.findByWorkspaceIdOrderByCreatedAtDesc(workspace.getId()).size();

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1110)); // WORKSPACE_ALREADY_MEMBER

        long invitationCountAfter = workspaceInvitationRepository.findByWorkspaceIdOrderByCreatedAtDesc(workspace.getId()).size();
        assertEquals(invitationCountBefore, invitationCountAfter);

        WorkspaceInvitation original = workspaceInvitationRepository.findById(invitationId).orElseThrow();
        assertEquals(InvitationStatus.ACCEPTED, original.getStatus());
    }

    // F2: PENDING -> DECLINED, then a fresh re-invite creates a brand-new PENDING row (distinct id) —
    // the old DECLINED row is never resurrected.
    @Test
    void invitation_declinedTarget_reinviteCreatesFreshPendingInvitation() throws Exception {
        User admin = newUser("f2b_admin");
        User target = newUser("f2b_target");
        Profile profile = profileRepository.save(Profile.builder().name("F2bProfile").build());
        Workspace workspace = newActiveWorkspace("F2bWs", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        String firstInvitationId = invite(admin, target, workspace);
        mockMvc.perform(post("/api/v1/invitations/" + firstInvitationId + "/decline")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());

        String secondInvitationId = invite(admin, target, workspace);
        assertNotEquals(firstInvitationId, secondInvitationId);

        WorkspaceInvitation original = workspaceInvitationRepository.findById(firstInvitationId).orElseThrow();
        assertEquals(InvitationStatus.DECLINED, original.getStatus());
        WorkspaceInvitation fresh = workspaceInvitationRepository.findById(secondInvitationId).orElseThrow();
        assertEquals(InvitationStatus.PENDING, fresh.getStatus());
    }

    // F2: PENDING -> REVOKED (B3), then a fresh re-invite creates a brand-new PENDING row (distinct id).
    @Test
    void invitation_revokedInvitation_reinviteCreatesFreshPendingInvitation() throws Exception {
        User admin = newUser("f2c_admin");
        User target = newUser("f2c_target");
        Profile profile = profileRepository.save(Profile.builder().name("F2cProfile").build());
        Workspace workspace = newActiveWorkspace("F2cWs", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        String firstInvitationId = invite(admin, target, workspace);
        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations/" + firstInvitationId + "/revoke")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());

        String secondInvitationId = invite(admin, target, workspace);
        assertNotEquals(firstInvitationId, secondInvitationId);

        WorkspaceInvitation original = workspaceInvitationRepository.findById(firstInvitationId).orElseThrow();
        assertEquals(InvitationStatus.REVOKED, original.getStatus());
        WorkspaceInvitation fresh = workspaceInvitationRepository.findById(secondInvitationId).orElseThrow();
        assertEquals(InvitationStatus.PENDING, fresh.getStatus());
    }

    // F2 (F0 lazy-check): a stale PENDING row whose expiresAt has already passed is lazily flipped to
    // EXPIRED by the next invite call, which then creates a fresh PENDING row (distinct id) — the
    // stale row is never reused, matching the same lazy-write-on-read mechanism used by C1 accept.
    @Test
    void invitation_stalePendingPastExpiry_reinviteLazilyExpiresAndCreatesFreshPendingInvitation() throws Exception {
        User admin = newUser("f2d_admin");
        User target = newUser("f2d_target");
        Profile profile = profileRepository.save(Profile.builder().name("F2dProfile").build());
        Workspace workspace = newActiveWorkspace("F2dWs", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        WorkspaceInvitation stale = workspaceInvitationRepository.save(WorkspaceInvitation.builder()
                .workspaceId(workspace.getId())
                .invitedUserId(target.getId())
                .invitedById(admin.getId())
                .role(WorkspaceRole.MEMBER)
                .token(UUID.randomUUID().toString())
                .status(InvitationStatus.PENDING)
                .expiresAt(LocalDateTime.now().minusDays(1))
                .build());

        String freshInvitationId = invite(admin, target, workspace);
        assertNotEquals(stale.getId(), freshInvitationId);

        WorkspaceInvitation staleAfter = workspaceInvitationRepository.findById(stale.getId()).orElseThrow();
        assertEquals(InvitationStatus.EXPIRED, staleAfter.getStatus());
        WorkspaceInvitation fresh = workspaceInvitationRepository.findById(freshInvitationId).orElseThrow();
        assertEquals(InvitationStatus.PENDING, fresh.getStatus());
        assertTrue(fresh.getExpiresAt().isAfter(LocalDateTime.now()));
    }
}
