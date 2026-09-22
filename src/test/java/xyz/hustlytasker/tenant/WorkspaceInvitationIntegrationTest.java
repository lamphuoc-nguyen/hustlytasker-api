package xyz.hustlytasker.tenant;

import org.junit.jupiter.api.Assertions;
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
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
public class WorkspaceInvitationIntegrationTest {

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
    private ProfileAccessRepository profileAccessRepository;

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

    private String inviteBody(String usernameOrEmail, String role) {
        return "{\"usernameOrEmail\":\"" + usernameOrEmail + "\",\"role\":\"" + role + "\"}";
    }

    // B2 bước 8: cùng Profile -> direct add, không qua PENDING.
    @Test
    void inviteToWorkspace_sameProfile_directAddsWithoutInvitation() throws Exception {
        User admin = newUser("b2_da_admin");
        User target = newUser("b2_da_target");
        Profile profile = profileRepository.save(Profile.builder().name("B2DirectAddProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(target.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B2DaWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.directAdd").value(true))
                .andExpect(jsonPath("$.data.memberId").exists());

        Assertions.assertTrue(workspaceMemberRepository.existsByUserIdAndWorkspaceId(target.getId(), workspace.getId()));
        Assertions.assertTrue(workspaceInvitationRepository.findByWorkspaceIdAndInvitedUserIdAndStatus(
                workspace.getId(), target.getId(), InvitationStatus.PENDING).isEmpty());
    }

    // F03-3: rule "CLIENT không được vào Workspace" trước đây chỉ enforce ở nhánh accept (C1 bước 5).
    // Nhánh direct-add chỉ hỏi existsByUserIdAndProfileId (không lọc role) nên CLIENT thành
    // WorkspaceMember ngay lập tức, không qua PENDING, không ai bấm accept — kể cả với role=ADMIN.
    @Test
    void inviteToWorkspace_targetIsClientOfSameProfile_isRejectedOnDirectAddBranch() throws Exception {
        User owner = newUser("f033_owner");
        User target = newUser("f033_target");
        Profile profile = profileRepository.save(Profile.builder().name("F033Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(target.getId()).profileId(profile.getId()).role(ProfileRole.CLIENT).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("F033Ws").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "ADMIN")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1115));

        Assertions.assertFalse(workspaceMemberRepository.existsByUserIdAndWorkspaceId(target.getId(), workspace.getId()));
    }

    // F03-4 (b): direct-add phải thu hồi mọi lời mời PENDING còn sót của đúng cặp (workspace, user).
    // Nếu để lại, target accept lời mời cũ sau đó sẽ ghi đè role vừa cấp — đường vòng qua cả
    // ensureNotLastOwner (B2 bước 7 chỉ chặn TẠO MỚI lời mời cho người đã là member).
    @Test
    void inviteToWorkspace_directAdd_revokesLeftoverPendingInvitation() throws Exception {
        User owner = newUser("f034_owner");
        User target = newUser("f034_target");
        Profile profile = profileRepository.save(Profile.builder().name("F034Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("F034Ws").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        // Bước 1: target còn ở ngoài Profile -> lời mời PENDING bình thường.
        var inviteResult = mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.directAdd").value(false))
                .andReturn();
        String invitationId = inviteResult.getResponse().getContentAsString().split("\"invitationId\":\"")[1].split("\"")[0];

        // Bước 2: target vào Profile bằng đường khác (E2 approve cross-team) -> lần mời sau đi nhánh direct-add.
        profileAccessRepository.save(ProfileAccess.builder().userId(target.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "OWNER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.directAdd").value(true));

        Assertions.assertEquals(InvitationStatus.REVOKED,
                workspaceInvitationRepository.findById(invitationId).orElseThrow().getStatus());
        Assertions.assertEquals(WorkspaceRole.OWNER,
                workspaceMemberRepository.findByUserIdAndWorkspaceId(target.getId(), workspace.getId()).orElseThrow().getRole());
    }

    // B2 bước 9: khác Profile -> tạo WorkspaceInvitation PENDING.
    @Test
    void inviteToWorkspace_differentProfile_createsPendingInvitation() throws Exception {
        User admin = newUser("b2_pi_admin");
        User target = newUser("b2_pi_target");
        Profile profile = profileRepository.save(Profile.builder().name("B2PendingProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B2PiWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.directAdd").value(false))
                .andExpect(jsonPath("$.data.reinvite").value(false))
                .andExpect(jsonPath("$.data.invitationId").exists());

        var invitation = workspaceInvitationRepository.findByWorkspaceIdAndInvitedUserIdAndStatus(
                workspace.getId(), target.getId(), InvitationStatus.PENDING);
        Assertions.assertTrue(invitation.isPresent());
        Assertions.assertFalse(workspaceMemberRepository.existsByUserIdAndWorkspaceId(target.getId(), workspace.getId()));
    }

    // OC D3 (OPEN_ITEMS N56): đăng ký/đăng nhập đều `toLowerCase().trim()` chuỗi nhập, đường mời thì không — mời bằng
    // "  USER@EXAMPLE.COM  " hoặc "  Username " nhận 404/1001 dù đăng nhập bằng đúng chuỗi đó vẫn được. Chuẩn hoá ở đầu
    // inviteToWorkspace, cùng khuôn AuthServiceImpl.
    @Test
    void inviteToWorkspace_identifierWithCaseAndWhitespace_isNormalisedBeforeLookup() throws Exception {
        User admin = newUser("d3_norm_admin");
        User target = newUser("d3_norm_target");
        Profile profile = profileRepository.save(Profile.builder().name("D3NormProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("D3NormWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        // Email: hoa + khoảng trắng hai đầu.
        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody("  " + target.getEmail().toUpperCase() + "  ", "MEMBER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.invitationId").exists());
        Assertions.assertTrue(workspaceInvitationRepository.findByWorkspaceIdAndInvitedUserIdAndStatus(
                workspace.getId(), target.getId(), InvitationStatus.PENDING).isPresent());

        // Username: cùng chuỗi hoa + khoảng trắng — mời lại người đang PENDING là update-in-place (reinvite=true), không 404.
        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(" " + target.getUsername().toUpperCase() + " ", "MEMBER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reinvite").value(true));
    }

    // B2 bước 9: mời lại người đang có PENDING -> update-in-place, refresh expiresAt, reinvite=true.
    @Test
    void inviteToWorkspace_reinvitePendingTarget_refreshesExpiryAndKeepsSameInvitation() throws Exception {
        User admin = newUser("b2_ri_admin");
        User target = newUser("b2_ri_target");
        Profile profile = profileRepository.save(Profile.builder().name("B2ReinviteProfile").build());
        // OWNER (không phải ADMIN) vì lần mời lại thứ 2 dùng role=ADMIN -> cần vượt qua guard B2 bước 3.
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B2RiWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        var firstResult = mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isOk())
                .andReturn();
        String firstInvitationId = firstResult.getResponse().getContentAsString().split("\"invitationId\":\"")[1].split("\"")[0];

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reinvite").value(true))
                .andExpect(jsonPath("$.data.invitationId").value(firstInvitationId));

        WorkspaceInvitation updated = workspaceInvitationRepository.findById(firstInvitationId).orElseThrow();
        Assertions.assertEquals(WorkspaceRole.ADMIN, updated.getRole());
        Assertions.assertEquals(InvitationStatus.PENDING, updated.getStatus());
    }

    // B2 bước 7: target đã là member -> idempotent, lỗi rõ ràng WORKSPACE_ALREADY_MEMBER.
    @Test
    void inviteToWorkspace_targetAlreadyMember_isRejected() throws Exception {
        User admin = newUser("b2_am_admin");
        User target = newUser("b2_am_target");
        Profile profile = profileRepository.save(Profile.builder().name("B2AlreadyMemberProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B2AmWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(target.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1110));
    }

    // B2 bước 2 (gap phát hiện từ code thật): mời vào workspace đã soft-delete -> WORKSPACE_NOT_ACTIVE,
    // không tạo WorkspaceInvitation. Xác nhận B2 không dựa nhầm vào verifyWorkspaceAccess để loại trừ trash.
    @Test
    void inviteToWorkspace_workspaceSoftDeleted_isRejectedAndNoInvitationCreated() throws Exception {
        User admin = newUser("b2_nd_admin");
        User target = newUser("b2_nd_target");
        Profile profile = profileRepository.save(Profile.builder().name("B2NotActiveProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("B2NdWs").profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(LocalDateTime.now())
                .hardDeleteAfter(LocalDateTime.now().plusDays(29))
                .build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1109));

        Assertions.assertTrue(workspaceInvitationRepository.findByWorkspaceIdAndInvitedUserIdAndStatus(
                workspace.getId(), target.getId(), InvitationStatus.PENDING).isEmpty());
    }

    // B2 bước 3 + Test bắt buộc theo checklist: gọi thẳng B2 (không qua B1) với role=ADMIN, caller chỉ là
    // ADMIN (không phải OWNER) của Profile -> vẫn phải bị chặn, xác nhận guard nằm ở service layer B2.
    @Test
    void inviteToWorkspace_calledDirectly_adminGrantingAdminRole_isBlockedEvenBypassingB1() throws Exception {
        User admin = newUser("b2_bypass_admin");
        User target = newUser("b2_bypass_target");
        Profile profile = profileRepository.save(Profile.builder().name("B2BypassProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B2BypassWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        // Gọi thẳng POST /workspaces/{workspaceId}/invitations (B2), KHÔNG qua /profiles/{profileId}/workspaces/{workspaceId}/invitations (B1).
        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "ADMIN")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));
    }

    // B2 bước 1: role dưới ADMIN (MEMBER) không được mời -> 403 generic.
    @Test
    void inviteToWorkspace_callerBelowAdmin_returnsForbidden() throws Exception {
        User member = newUser("b2_low_member");
        User target = newUser("b2_low_target");
        Profile profile = profileRepository.save(Profile.builder().name("B2LowRoleProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B2LowWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(member.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(member))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    // G6-style IDOR: real-but-foreign workspaceId vs. random UUID -> byte-identical generic response.
    @Test
    void inviteToWorkspace_foreignWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("b2_idor_intruder");
        User owner = newUser("b2_idor_owner");
        User target = newUser("b2_idor_target");
        Profile profile = profileRepository.save(Profile.builder().name("B2IdorProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B2IdorWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        var realResult = mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(post("/api/v1/workspaces/" + UUID.randomUUID() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isForbidden())
                .andReturn();

        Assertions.assertEquals(
                realResult.getResponse().getContentAsString(),
                randomResult.getResponse().getContentAsString());
    }

    // B2 bước 6: rate limit cặp (workspace, target) — 5 lời mời/24h. Dùng khác Profile để mỗi lần gọi
    // đi qua nhánh re-invite (update-in-place) thay vì bị chặn sớm bởi WORKSPACE_ALREADY_MEMBER.
    @Test
    void inviteToWorkspace_targetRateLimitExceeded_returnsTooManyRequests() throws Exception {
        User admin = newUser("b2_rlt_admin");
        User target = newUser("b2_rlt_target");
        Profile profile = profileRepository.save(Profile.builder().name("B2RateLimitTargetProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B2RltWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                            .with(csrf())
                            .header("Authorization", bearerFor(admin))
                            .contentType("application/json")
                            .content(inviteBody(target.getUsername(), "MEMBER")))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isTooManyRequests());
    }

    // B2 bước 4: rate limit caller — 40 lời mời/giờ, không giới hạn theo 1 workspace/target cụ thể.
    @Test
    void inviteToWorkspace_callerRateLimitExceeded_returnsTooManyRequests() throws Exception {
        User admin = newUser("b2_rlc_admin");
        Profile profile = profileRepository.save(Profile.builder().name("B2RateLimitCallerProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B2RlcWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        for (int i = 0; i < 40; i++) {
            User target = newUser("b2_rlc_target_" + i);
            mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                            .with(csrf())
                            .header("Authorization", bearerFor(admin))
                            .contentType("application/json")
                            .content(inviteBody(target.getUsername(), "MEMBER")))
                    .andExpect(status().isOk());
        }

        User overflowTarget = newUser("b2_rlc_overflow");
        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(overflowTarget.getUsername(), "MEMBER")))
                .andExpect(status().isTooManyRequests());
    }

    // B1: nested route xác nhận workspaceId thuộc đúng profileId trong path -> mismatch bị chặn generic.
    @Test
    void inviteToWorkspaceViaProfile_mismatchedProfileId_isRejected() throws Exception {
        User admin = newUser("b1_mismatch_admin");
        User target = newUser("b1_mismatch_target");
        Profile realProfile = profileRepository.save(Profile.builder().name("B1RealProfile").build());
        Profile wrongProfile = profileRepository.save(Profile.builder().name("B1WrongProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B1MismatchWs").profileId(realProfile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        mockMvc.perform(post("/api/v1/profiles/" + wrongProfile.getId() + "/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    // B1: nested route đúng profileId -> hành vi giống hệt gọi thẳng B2.
    @Test
    void inviteToWorkspaceViaProfile_matchingProfileId_succeeds() throws Exception {
        User admin = newUser("b1_match_admin");
        User target = newUser("b1_match_target");
        Profile profile = profileRepository.save(Profile.builder().name("B1MatchProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B1MatchWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.directAdd").value(false))
                .andExpect(jsonPath("$.data.invitationId").exists());
    }

    // B3: revoke 1 invitation PENDING -> REVOKED; gọi lại lần 2 idempotent, không lỗi.
    @Test
    void revokeInvitation_pending_setsRevokedAndIsIdempotentOnSecondCall() throws Exception {
        User admin = newUser("b3_revoke_admin");
        User target = newUser("b3_revoke_target");
        Profile profile = profileRepository.save(Profile.builder().name("B3RevokeProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("B3RevokeWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        var inviteResult = mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isOk())
                .andReturn();
        String invitationId = inviteResult.getResponse().getContentAsString().split("\"invitationId\":\"")[1].split("\"")[0];

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations/" + invitationId + "/revoke")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());
        Assertions.assertEquals(InvitationStatus.REVOKED, workspaceInvitationRepository.findById(invitationId).orElseThrow().getStatus());

        // Idempotent: gọi lại không lỗi, vẫn REVOKED.
        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations/" + invitationId + "/revoke")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk());
        Assertions.assertEquals(InvitationStatus.REVOKED, workspaceInvitationRepository.findById(invitationId).orElseThrow().getStatus());
    }

    // G6: B3 — invitationId thật nhưng thuộc 1 Workspace KHÁC (admin chỉ có quyền trên workspaceA) vs
    // id ngẫu nhiên trong cùng workspaceA -> response byte-identical (INVITATION_NOT_FOUND).
    @Test
    void revokeInvitation_invitationFromAnotherWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User adminA = newUser("g6_b3_admin_a");
        User adminB = newUser("g6_b3_admin_b");
        User target = newUser("g6_b3_target");
        Profile profileA = profileRepository.save(Profile.builder().name("G6B3ProfileA").build());
        Profile profileB = profileRepository.save(Profile.builder().name("G6B3ProfileB").build());
        Workspace workspaceA = workspaceRepository.save(Workspace.builder().name("G6B3WsA").profileId(profileA.getId()).status(WorkspaceStatus.ACTIVE).build());
        Workspace workspaceB = workspaceRepository.save(Workspace.builder().name("G6B3WsB").profileId(profileB.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(adminA.getId()).workspaceId(workspaceA.getId()).role(WorkspaceRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(adminB.getId()).workspaceId(workspaceB.getId()).role(WorkspaceRole.ADMIN).build());

        var inviteResult = mockMvc.perform(post("/api/v1/workspaces/" + workspaceB.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(adminB))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "MEMBER")))
                .andExpect(status().isOk())
                .andReturn();
        String foreignInvitationId = inviteResult.getResponse().getContentAsString().split("\"invitationId\":\"")[1].split("\"")[0];

        var realResult = mockMvc.perform(post("/api/v1/workspaces/" + workspaceA.getId() + "/invitations/" + foreignInvitationId + "/revoke")
                        .with(csrf())
                        .header("Authorization", bearerFor(adminA)))
                .andExpect(status().isNotFound())
                .andReturn();

        var randomResult = mockMvc.perform(post("/api/v1/workspaces/" + workspaceA.getId() + "/invitations/" + UUID.randomUUID() + "/revoke")
                        .with(csrf())
                        .header("Authorization", bearerFor(adminA)))
                .andExpect(status().isNotFound())
                .andReturn();

        Assertions.assertEquals(
                realResult.getResponse().getContentAsString(),
                randomResult.getResponse().getContentAsString());
        // Không bị ảnh hưởng: invitation thật ở workspaceB vẫn PENDING.
        Assertions.assertEquals(InvitationStatus.PENDING, workspaceInvitationRepository.findById(foreignInvitationId).orElseThrow().getStatus());
    }

    // B4: roster của Profile trả về mọi ProfileAccess kèm thông tin user.
    @Test
    void getProfileMembers_returnsRosterWithUserDetails() throws Exception {
        User owner = newUser("b4_owner");
        User teamUser = newUser("b4_user");
        Profile profile = profileRepository.save(Profile.builder().name("B4Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(teamUser.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/members")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[?(@.userId=='" + owner.getId() + "')].username").exists());
    }

    // Audit 2026-09-12 (High): guard B2 bước 3 chỉ soi role=ADMIN, nên workspace ADMIN (không phải OWNER của
    // Profile) mời thẳng role=OWNER là vượt qua — đúng loại đường vòng F03-1 đã vá ở changeMemberRole. Nhánh
    // direct-add nặng nhất: target thành OWNER ngay, không ai bấm accept.
    @Test
    void inviteToWorkspace_workspaceAdminWithoutProfileOwner_cannotDirectAddAnOwner() throws Exception {
        User owner = newUser("inv_own_owner");
        User admin = newUser("inv_own_admin");
        User target = newUser("inv_own_target");
        Profile profile = profileRepository.save(Profile.builder().name("InvOwnProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(target.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("InvOwnWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "OWNER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));

        Assertions.assertFalse(workspaceMemberRepository.existsByUserIdAndWorkspaceId(target.getId(), workspace.getId()));
    }

    // Cùng bản vá, nhánh PENDING: lời mời role=OWNER không được tạo ra — accept sau đó sẽ ghi OWNER.
    @Test
    void inviteToWorkspace_workspaceAdminWithoutProfileOwner_cannotSendAPendingOwnerInvitation() throws Exception {
        User owner = newUser("inv_ownp_owner");
        User admin = newUser("inv_ownp_admin");
        User target = newUser("inv_ownp_target");
        Profile profile = profileRepository.save(Profile.builder().name("InvOwnPendingProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("InvOwnPWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin))
                        .contentType("application/json")
                        .content(inviteBody(target.getUsername(), "OWNER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));

        Assertions.assertTrue(workspaceInvitationRepository.findByWorkspaceIdAndInvitedUserIdAndStatus(
                workspace.getId(), target.getId(), InvitationStatus.PENDING).isEmpty());
    }
}
