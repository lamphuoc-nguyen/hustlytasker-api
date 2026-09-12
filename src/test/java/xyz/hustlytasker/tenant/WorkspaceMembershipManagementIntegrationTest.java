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
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// Giai đoạn D: change role (D1), remove member (D2), guard chống mất OWNER cuối (D3), leave (D4).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
public class WorkspaceMembershipManagementIntegrationTest {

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
    private ProfileAccessRepository profileAccessRepository;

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

    private Workspace newWorkspace(String name, String profileId) {
        return workspaceRepository.save(Workspace.builder().name(name).profileId(profileId).status(WorkspaceStatus.ACTIVE).build());
    }

    private void addMember(String userId, String workspaceId, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(userId).workspaceId(workspaceId).role(role).build());
    }

    private void grantProfileAccess(String userId, String profileId, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(userId).profileId(profileId).role(role).build());
    }

    // D1: ADMIN can demote/promote within roles that don't require Profile OWNER.
    @Test
    void changeMemberRole_asAdmin_changesTargetToMemberSuccessfully() throws Exception {
        User admin = newUser("d1_admin_" + UUID.randomUUID());
        User owner = newUser("d1_owner_" + UUID.randomUUID());
        User target = newUser("d1_target_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D1MgmtProfile").build());
        Workspace workspace = newWorkspace("D1MgmtWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(admin.getId(), workspace.getId(), WorkspaceRole.ADMIN);
        addMember(target.getId(), workspace.getId(), WorkspaceRole.ADMIN);

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/members/" + target.getId() + "/role")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content("{\"role\":\"MEMBER\"}"))
                .andExpect(status().isOk());

        WorkspaceMember updated = workspaceMemberRepository.findByUserIdAndWorkspaceId(target.getId(), workspace.getId()).orElseThrow();
        assertEquals(WorkspaceRole.MEMBER, updated.getRole());
    }

    // F03-1: rule "chỉ OWNER của Profile được cấp quyền ADMIN" là rule của hệ thống, không phải của
    // riêng luồng invite. Trước khi vá, đây chính là đường vòng 1-request qua guard B2 bước 3: caller
    // là workspace ADMIN nhưng chỉ ADMIN (không phải OWNER) của Profile -> phải bị chặn.
    @Test
    void changeMemberRole_workspaceAdminWithoutProfileOwner_cannotGrantAdmin() throws Exception {
        User admin = newUser("f031_admin_" + UUID.randomUUID());
        User owner = newUser("f031_owner_" + UUID.randomUUID());
        User target = newUser("f031_target_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("F031Profile").build());
        grantProfileAccess(admin.getId(), profile.getId(), ProfileRole.ADMIN);
        Workspace workspace = newWorkspace("F031Ws", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(admin.getId(), workspace.getId(), WorkspaceRole.ADMIN);
        addMember(target.getId(), workspace.getId(), WorkspaceRole.MEMBER);

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/members/" + target.getId() + "/role")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));

        WorkspaceMember unchanged = workspaceMemberRepository.findByUserIdAndWorkspaceId(target.getId(), workspace.getId()).orElseThrow();
        assertEquals(WorkspaceRole.MEMBER, unchanged.getRole());
    }

    // F03-1 biến thể nặng hơn: workspace ADMIN tự nâng CHÍNH MÌNH lên OWNER chỉ bằng 1 request —
    // newRole=OWNER còn bỏ qua cả ensureNotLastOwner nên trước đây không guard nào chạm tới.
    @Test
    void changeMemberRole_workspaceAdminSelfPromotionToOwner_isBlocked() throws Exception {
        User admin = newUser("f031b_admin_" + UUID.randomUUID());
        User owner = newUser("f031b_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("F031bProfile").build());
        grantProfileAccess(admin.getId(), profile.getId(), ProfileRole.ADMIN);
        Workspace workspace = newWorkspace("F031bWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(admin.getId(), workspace.getId(), WorkspaceRole.ADMIN);

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/members/" + admin.getId() + "/role")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content("{\"role\":\"OWNER\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));

        WorkspaceMember unchanged = workspaceMemberRepository.findByUserIdAndWorkspaceId(admin.getId(), workspace.getId()).orElseThrow();
        assertEquals(WorkspaceRole.ADMIN, unchanged.getRole());
    }

    // F03-1 mặt tích cực: caller LÀ OWNER của Profile -> vẫn cấp được ADMIN như B2 cho phép.
    @Test
    void changeMemberRole_asProfileOwner_grantsAdminSuccessfully() throws Exception {
        User owner = newUser("f031c_owner_" + UUID.randomUUID());
        User target = newUser("f031c_target_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("F031cProfile").build());
        grantProfileAccess(owner.getId(), profile.getId(), ProfileRole.OWNER);
        Workspace workspace = newWorkspace("F031cWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(target.getId(), workspace.getId(), WorkspaceRole.MEMBER);

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/members/" + target.getId() + "/role")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isOk());

        WorkspaceMember updated = workspaceMemberRepository.findByUserIdAndWorkspaceId(target.getId(), workspace.getId()).orElseThrow();
        assertEquals(WorkspaceRole.ADMIN, updated.getRole());
    }

    // D1 + D6: a plain MEMBER cannot change another member's role -> generic 403.
    @Test
    void changeMemberRole_asMember_returnsForbidden() throws Exception {
        User caller = newUser("d1b_member_" + UUID.randomUUID());
        User owner = newUser("d1b_owner_" + UUID.randomUUID());
        User target = newUser("d1b_target_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D1bProfile").build());
        Workspace workspace = newWorkspace("D1bWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(caller.getId(), workspace.getId(), WorkspaceRole.MEMBER);
        addMember(target.getId(), workspace.getId(), WorkspaceRole.MEMBER);

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/members/" + target.getId() + "/role")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller))
                        .contentType("application/json")
                        .content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    // D1 + D3: demoting the sole remaining OWNER is blocked.
    @Test
    void changeMemberRole_lastOwnerDemoted_isRejected() throws Exception {
        User owner = newUser("d3a_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D3aProfile").build());
        // F03-1: newRole=ADMIN giờ yêu cầu caller là OWNER của Profile — cấp quyền đó để test này
        // vẫn dừng đúng ở guard D3 (OWNER cuối) chứ không bị chặn sớm bởi guard mới.
        grantProfileAccess(owner.getId(), profile.getId(), ProfileRole.OWNER);
        Workspace workspace = newWorkspace("D3aWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/members/" + owner.getId() + "/role")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1116));

        WorkspaceMember unchanged = workspaceMemberRepository.findByUserIdAndWorkspaceId(owner.getId(), workspace.getId()).orElseThrow();
        assertEquals(WorkspaceRole.OWNER, unchanged.getRole());
    }

    // D1 + D3: demoting one of two OWNERs is allowed (not the last one).
    @Test
    void changeMemberRole_ownerDemotedWithAnotherOwnerPresent_succeeds() throws Exception {
        User owner1 = newUser("d3b_owner1_" + UUID.randomUUID());
        User owner2 = newUser("d3b_owner2_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D3bMgmtProfile").build());
        // F03-1: newRole=ADMIN yêu cầu caller là OWNER của Profile.
        grantProfileAccess(owner1.getId(), profile.getId(), ProfileRole.OWNER);
        Workspace workspace = newWorkspace("D3bMgmtWs", profile.getId());
        addMember(owner1.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(owner2.getId(), workspace.getId(), WorkspaceRole.OWNER);

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/members/" + owner2.getId() + "/role")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner1))
                        .contentType("application/json")
                        .content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isOk());

        WorkspaceMember updated = workspaceMemberRepository.findByUserIdAndWorkspaceId(owner2.getId(), workspace.getId()).orElseThrow();
        assertEquals(WorkspaceRole.ADMIN, updated.getRole());
    }

    // D1: target isn't a member of this Workspace -> clear business error, not IDOR-generic
    // (caller already proved ADMIN+ on a real Workspace).
    @Test
    void changeMemberRole_targetNotAMember_returnsNotFound() throws Exception {
        User admin = newUser("d1c_admin_" + UUID.randomUUID());
        User stranger = newUser("d1c_stranger_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D1cProfile").build());
        Workspace workspace = newWorkspace("D1cWs", profile.getId());
        addMember(admin.getId(), workspace.getId(), WorkspaceRole.ADMIN);

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/members/" + stranger.getId() + "/role")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content("{\"role\":\"MEMBER\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1117));
    }

    // D2: ADMIN removes a MEMBER -> WorkspaceMember row hard-deleted.
    @Test
    void removeMember_asAdmin_deletesMemberRecord() throws Exception {
        User admin = newUser("d2_admin_" + UUID.randomUUID());
        User target = newUser("d2_target_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D2MgmtProfile").build());
        Workspace workspace = newWorkspace("D2MgmtWs", profile.getId());
        addMember(admin.getId(), workspace.getId(), WorkspaceRole.ADMIN);
        addMember(target.getId(), workspace.getId(), WorkspaceRole.MEMBER);

        mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId() + "/members/" + target.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());

        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(target.getId(), workspace.getId()).isEmpty());
    }

    // D2 + D3: removing the sole remaining OWNER is blocked.
    // Audit 2026-09-12: caller đổi từ ADMIN sang chính OWNER đó — ADMIN đụng OWNER nay dừng sớm hơn ở guard
    // hạng (1338, xem removeMember_workspaceAdminRemovingAnOwner_isBlocked), nên muốn chạm đúng guard OWNER-cuối
    // thì caller phải ngang hạng với target.
    @Test
    void removeMember_lastOwner_isRejected() throws Exception {
        User owner = newUser("d3c_owner_" + UUID.randomUUID());
        User admin = newUser("d3c_admin_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D3cProfile").build());
        Workspace workspace = newWorkspace("D3cWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(admin.getId(), workspace.getId(), WorkspaceRole.ADMIN);

        mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId() + "/members/" + owner.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1116));

        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(owner.getId(), workspace.getId()).isPresent());
    }

    // Audit 2026-09-12 (High): workspace ADMIN hạ role một OWNER — trước bản vá không guard nào so hạng caller với
    // target (cấp Profile có ensureCanActOn từ F03-2, cấp Workspace thì không). HAI OWNER để guard OWNER-cuối không
    // che mất lỗi đang ghim.
    @Test
    void changeMemberRole_workspaceAdminDemotingAnOwner_isBlocked() throws Exception {
        User owner1 = newUser("rank_c_owner1_" + UUID.randomUUID());
        User owner2 = newUser("rank_c_owner2_" + UUID.randomUUID());
        User admin = newUser("rank_c_admin_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("RankCProfile").build());
        Workspace workspace = newWorkspace("RankCWs", profile.getId());
        addMember(owner1.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(owner2.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(admin.getId(), workspace.getId(), WorkspaceRole.ADMIN);

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/members/" + owner2.getId() + "/role")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content("{\"role\":\"MEMBER\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1338));

        WorkspaceMember unchanged = workspaceMemberRepository.findByUserIdAndWorkspaceId(owner2.getId(), workspace.getId()).orElseThrow();
        assertEquals(WorkspaceRole.OWNER, unchanged.getRole());
    }

    // Cùng bản vá, đường gỡ: ADMIN không gỡ được một OWNER (nửa sau của chuỗi chiếm quyền workspace).
    @Test
    void removeMember_workspaceAdminRemovingAnOwner_isBlocked() throws Exception {
        User owner1 = newUser("rank_r_owner1_" + UUID.randomUUID());
        User owner2 = newUser("rank_r_owner2_" + UUID.randomUUID());
        User admin = newUser("rank_r_admin_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("RankRProfile").build());
        Workspace workspace = newWorkspace("RankRWs", profile.getId());
        addMember(owner1.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(owner2.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(admin.getId(), workspace.getId(), WorkspaceRole.ADMIN);

        mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId() + "/members/" + owner2.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1338));

        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(owner2.getId(), workspace.getId()).isPresent());
    }

    // Guard hạng dùng "cao hơn HẲN" như ProfileMemberGuard: OWNER vẫn gỡ được OWNER khác, phần còn lại do guard
    // OWNER-cuối quyết. Chặn cả trường hợp ngang hạng thì ensureNotLastOwner thành code chết.
    @Test
    void removeMember_ownerRemovingAnotherOwner_succeeds() throws Exception {
        User owner1 = newUser("rank_o_owner1_" + UUID.randomUUID());
        User owner2 = newUser("rank_o_owner2_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("RankOProfile").build());
        Workspace workspace = newWorkspace("RankOWs", profile.getId());
        addMember(owner1.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(owner2.getId(), workspace.getId(), WorkspaceRole.OWNER);

        mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId() + "/members/" + owner2.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(owner1)))
                .andExpect(status().isOk());

        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(owner2.getId(), workspace.getId()).isEmpty());
    }

    // D2 + D6: MEMBER role cannot remove another member -> generic 403.
    @Test
    void removeMember_asMember_returnsForbidden() throws Exception {
        User owner = newUser("d2b_owner_" + UUID.randomUUID());
        User caller = newUser("d2b_member_" + UUID.randomUUID());
        User target = newUser("d2b_target_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D2bProfile").build());
        Workspace workspace = newWorkspace("D2bWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(caller.getId(), workspace.getId(), WorkspaceRole.MEMBER);
        addMember(target.getId(), workspace.getId(), WorkspaceRole.MEMBER);

        mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId() + "/members/" + target.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    // D4: a MEMBER (not the last OWNER) can leave freely.
    @Test
    void leaveWorkspace_asMember_deletesOwnMembership() throws Exception {
        User owner = newUser("d4_owner_" + UUID.randomUUID());
        User member = newUser("d4_member_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D4MgmtProfile").build());
        Workspace workspace = newWorkspace("D4MgmtWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);
        addMember(member.getId(), workspace.getId(), WorkspaceRole.MEMBER);

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/leave")
                        .with(csrf())
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isOk());

        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(member.getId(), workspace.getId()).isEmpty());
    }

    // D4 + D3: the sole remaining OWNER cannot leave.
    @Test
    void leaveWorkspace_asLastOwner_isRejected() throws Exception {
        User owner = newUser("d3d_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D3dProfile").build());
        Workspace workspace = newWorkspace("D3dWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/leave")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1116));

        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(owner.getId(), workspace.getId()).isPresent());
    }

    // D4: caller isn't a member of the Workspace at all -> generic 403 (not a distinct not-found).
    @Test
    void leaveWorkspace_notAMember_returnsForbidden() throws Exception {
        User outsider = newUser("d4b_outsider_" + UUID.randomUUID());
        User owner = newUser("d4b_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D4bProfile").build());
        Workspace workspace = newWorkspace("D4bWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/leave")
                        .with(csrf())
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    // G6: D1 - real-but-foreign workspaceId vs. random UUID -> byte-identical generic response.
    @Test
    void changeMemberRole_foreignWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("g6_d1_intruder_" + UUID.randomUUID());
        User owner = newUser("g6_d1_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("G6D1MgmtProfile").build());
        Workspace workspace = newWorkspace("G6D1MgmtWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);

        var realResult = mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId() + "/members/" + owner.getId() + "/role")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder))
                        .contentType("application/json")
                        .content("{\"role\":\"MEMBER\"}"))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(patch("/api/v1/workspaces/" + UUID.randomUUID() + "/members/" + owner.getId() + "/role")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder))
                        .contentType("application/json")
                        .content("{\"role\":\"MEMBER\"}"))
                .andExpect(status().isForbidden())
                .andReturn();

        assertEquals(realResult.getResponse().getContentAsString(), randomResult.getResponse().getContentAsString());
    }

    // G6: D2 - real-but-foreign workspaceId vs. random UUID -> byte-identical generic response.
    @Test
    void removeMember_foreignWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("g6_d2_intruder_" + UUID.randomUUID());
        User owner = newUser("g6_d2_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("G6D2MgmtProfile").build());
        Workspace workspace = newWorkspace("G6D2MgmtWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);

        var realResult = mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId() + "/members/" + owner.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(delete("/api/v1/workspaces/" + UUID.randomUUID() + "/members/" + owner.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        assertEquals(realResult.getResponse().getContentAsString(), randomResult.getResponse().getContentAsString());
    }

    // G6: D4 - real-but-foreign workspaceId (intruder has zero membership there) vs. random UUID ->
    // byte-identical generic response.
    @Test
    void leaveWorkspace_foreignWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("g6_d4_intruder_" + UUID.randomUUID());
        User owner = newUser("g6_d4_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("G6D4MgmtProfile").build());
        Workspace workspace = newWorkspace("G6D4MgmtWs", profile.getId());
        addMember(owner.getId(), workspace.getId(), WorkspaceRole.OWNER);

        var realResult = mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/leave")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(post("/api/v1/workspaces/" + UUID.randomUUID() + "/leave")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        assertEquals(realResult.getResponse().getContentAsString(), randomResult.getResponse().getContentAsString());
    }
}
