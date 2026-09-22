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

    // ---------- OC D1 (N54, Q-OC-13 = a): unique chỉ còn phủ PENDING ----------
    //
    // Unique V1 (workspaceId, invitedUserId, status) phủ MỌI status, nên lần THỨ HAI một cặp rơi vào cùng một status kết
    // thúc là va. V50 đổi thành partial `WHERE status = 'PENDING'`: bất biến thật chỉ là "một lời mời đang mở mỗi cặp";
    // hàng lịch sử DECLINED/EXPIRED/REVOKED được giữ không giới hạn (cố ý khác hệ cũ, hệ cũ xoá cứng).

    private WorkspaceInvitation savedInvitation(Workspace workspace, User target, User admin, InvitationStatus status, LocalDateTime expiresAt) {
        return workspaceInvitationRepository.save(WorkspaceInvitation.builder()
                .workspaceId(workspace.getId())
                .invitedUserId(target.getId())
                .invitedById(admin.getId())
                .role(WorkspaceRole.MEMBER)
                .token(UUID.randomUUID().toString())
                .status(status)
                .expiresAt(expiresAt)
                .build());
    }

    // N54 (2): mời → từ chối → mời lại → từ chối lần hai. Trước V50 hàng DECLINED thứ hai va unique lúc commit ⇒ 400
    // (handler DataIntegrityViolation chung, đo được ở lượt đỏ 2026-09-22 — N54 đoán 500).
    @Test
    void invitation_declinedTwiceForSamePair_secondDeclineSucceedsAndKeepsBothRows() throws Exception {
        User admin = newUser("d1_dec_admin");
        User target = newUser("d1_dec_target");
        Profile profile = profileRepository.save(Profile.builder().name("D1DecProfile").build());
        Workspace workspace = newActiveWorkspace("D1DecWs", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        String first = invite(admin, target, workspace);
        mockMvc.perform(post("/api/v1/invitations/" + first + "/decline").with(csrf()).header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());
        String second = invite(admin, target, workspace);
        assertNotEquals(first, second);

        mockMvc.perform(post("/api/v1/invitations/" + second + "/decline").with(csrf()).header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());

        assertEquals(InvitationStatus.DECLINED, workspaceInvitationRepository.findById(first).orElseThrow().getStatus());
        assertEquals(InvitationStatus.DECLINED, workspaceInvitationRepository.findById(second).orElseThrow().getStatus());
        assertEquals(2, workspaceInvitationRepository
                .findByWorkspaceIdAndStatusOrderByCreatedAtDesc(workspace.getId(), InvitationStatus.DECLINED).size());
    }

    // N54 (3): mời → thu hồi → mời lại → thu hồi lần hai. Trước V50: `save()` không bắt lỗi ⇒ 400 (cùng handler trên).
    @Test
    void invitation_revokedTwiceForSamePair_secondRevokeSucceedsAndKeepsBothRows() throws Exception {
        User admin = newUser("d1_rev_admin");
        User target = newUser("d1_rev_target");
        Profile profile = profileRepository.save(Profile.builder().name("D1RevProfile").build());
        Workspace workspace = newActiveWorkspace("D1RevWs", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        String first = invite(admin, target, workspace);
        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations/" + first + "/revoke")
                        .with(csrf()).header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());
        String second = invite(admin, target, workspace);
        assertNotEquals(first, second);

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations/" + second + "/revoke")
                        .with(csrf()).header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());

        assertEquals(InvitationStatus.REVOKED, workspaceInvitationRepository.findById(first).orElseThrow().getStatus());
        assertEquals(InvitationStatus.REVOKED, workspaceInvitationRepository.findById(second).orElseThrow().getStatus());
    }

    // N54 (1): cặp đã có một hàng EXPIRED, lại có một hàng PENDING quá hạn ⇒ mời lại phải lazy-write EXPIRED rồi tạo hàng
    // PENDING mới. Trước V50 UPDATE về EXPIRED va unique ⇒ bắt thành 409 INVITATION_RACE_CONFLICT sai nghĩa, cặp đó
    // không bao giờ mời lại được.
    @Test
    void invitation_expiredTwiceForSamePair_reinviteLazilyExpiresAndCreatesFreshPendingInvitation() throws Exception {
        User admin = newUser("d1_exp_admin");
        User target = newUser("d1_exp_target");
        Profile profile = profileRepository.save(Profile.builder().name("D1ExpProfile").build());
        Workspace workspace = newActiveWorkspace("D1ExpWs", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        WorkspaceInvitation olderExpired = savedInvitation(workspace, target, admin, InvitationStatus.EXPIRED, LocalDateTime.now().minusDays(30));
        WorkspaceInvitation stalePending = savedInvitation(workspace, target, admin, InvitationStatus.PENDING, LocalDateTime.now().minusDays(1));

        String fresh = invite(admin, target, workspace);

        assertNotEquals(stalePending.getId(), fresh);
        assertEquals(InvitationStatus.EXPIRED, workspaceInvitationRepository.findById(olderExpired.getId()).orElseThrow().getStatus());
        assertEquals(InvitationStatus.EXPIRED, workspaceInvitationRepository.findById(stalePending.getId()).orElseThrow().getStatus());
        assertEquals(InvitationStatus.PENDING, workspaceInvitationRepository.findById(fresh).orElseThrow().getStatus());
    }

    // N54 (1), nhánh accept: `InvitationLazyExpiryWriter` (REQUIRES_NEW) ghi EXPIRED khi đã có hàng EXPIRED cùng cặp.
    // Trước V50 câu CAS va unique trong transaction riêng ⇒ 400 lỗi chung (code khác 1114) thay vì 400/1114.
    @Test
    void invitation_acceptStalePendingWhenPairAlreadyHasExpiredRow_returnsExpiredNot500() throws Exception {
        User admin = newUser("d1_acc_admin");
        User target = newUser("d1_acc_target");
        Profile profile = profileRepository.save(Profile.builder().name("D1AccProfile").build());
        Workspace workspace = newActiveWorkspace("D1AccWs", profile.getId());

        savedInvitation(workspace, target, admin, InvitationStatus.EXPIRED, LocalDateTime.now().minusDays(30));
        WorkspaceInvitation stalePending = savedInvitation(workspace, target, admin, InvitationStatus.PENDING, LocalDateTime.now().minusDays(1));

        mockMvc.perform(post("/api/v1/invitations/" + stalePending.getId() + "/accept").with(csrf()).header("Authorization", bearerFor(target)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1114));

        assertEquals(InvitationStatus.EXPIRED, workspaceInvitationRepository.findById(stalePending.getId()).orElseThrow().getStatus());
        assertFalse(workspaceMemberRepository.existsByUserIdAndWorkspaceId(target.getId(), workspace.getId()));
    }

    // Bất biến còn lại sau V50: hai hàng PENDING cùng cặp vẫn bị DB chặn — đây là backstop của nhánh
    // `INVITATION_RACE_CONFLICT` trong createOrReinvite, không được mất khi đổi index.
    @Test
    void invitation_twoPendingRowsForSamePair_stillRejectedByDatabase() {
        User admin = newUser("d1_uni_admin");
        User target = newUser("d1_uni_target");
        Profile profile = profileRepository.save(Profile.builder().name("D1UniProfile").build());
        Workspace workspace = newActiveWorkspace("D1UniWs", profile.getId());

        savedInvitation(workspace, target, admin, InvitationStatus.PENDING, LocalDateTime.now().plusDays(14));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> savedInvitation(workspace, target, admin, InvitationStatus.PENDING, LocalDateTime.now().plusDays(14)));
    }
}
