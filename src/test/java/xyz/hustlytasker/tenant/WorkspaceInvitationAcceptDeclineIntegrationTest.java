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
import org.springframework.transaction.annotation.Transactional;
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

// F03 Giai đoạn C — chấp nhận/từ chối lời mời (accept/decline/me).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
public class WorkspaceInvitationAcceptDeclineIntegrationTest {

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

    private Workspace newActiveWorkspace(String name, String profileId) {
        return workspaceRepository.save(Workspace.builder().name(name).profileId(profileId).status(WorkspaceStatus.ACTIVE).build());
    }

    private WorkspaceInvitation newPendingInvitation(Workspace workspace, User target, User inviter, WorkspaceRole role, LocalDateTime expiresAt) {
        return workspaceInvitationRepository.save(WorkspaceInvitation.builder()
                .workspaceId(workspace.getId())
                .invitedUserId(target.getId())
                .invitedById(inviter.getId())
                .role(role)
                .token(UUID.randomUUID().toString())
                .status(InvitationStatus.PENDING)
                .expiresAt(expiresAt)
                .build());
    }

    // C1 bước 6-9: accept khác Profile -> tạo WorkspaceMember (role từ invitation) + ProfileAccess
    // (map MEMBER -> USER), status ACCEPTED, response trả đúng workspaceId/workspaceName.
    @Test
    void acceptInvitation_pendingDifferentProfile_createsMembershipAndAccess() throws Exception {
        User inviter = newUser("c1_ok_inviter");
        User target = newUser("c1_ok_target");
        Profile profile = profileRepository.save(Profile.builder().name("C1OkProfile").build());
        Workspace workspace = newActiveWorkspace("C1OkWs", profile.getId());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(inviter.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        WorkspaceInvitation invitation = newPendingInvitation(workspace, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspaceId").value(workspace.getId()))
                .andExpect(jsonPath("$.data.workspaceName").value("C1OkWs"));

        Assertions.assertEquals(InvitationStatus.ACCEPTED, workspaceInvitationRepository.findById(invitation.getId()).orElseThrow().getStatus());
        WorkspaceMember member = workspaceMemberRepository.findByUserIdAndWorkspaceId(target.getId(), workspace.getId()).orElseThrow();
        Assertions.assertEquals(WorkspaceRole.MEMBER, member.getRole());
        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(target.getId(), profile.getId()).orElseThrow();
        Assertions.assertEquals(ProfileRole.USER, access.getRole());
    }

    // C1 bước 7: role=ADMIN trong invitation -> map sang ProfileRole.ADMIN (không phải USER).
    @Test
    void acceptInvitation_adminRoleInvitation_mapsToProfileAdmin() throws Exception {
        User inviter = newUser("c1_admin_inviter");
        User target = newUser("c1_admin_target");
        Profile profile = profileRepository.save(Profile.builder().name("C1AdminProfile").build());
        Workspace workspace = newActiveWorkspace("C1AdminWs", profile.getId());
        WorkspaceInvitation invitation = newPendingInvitation(workspace, target, inviter, WorkspaceRole.ADMIN, LocalDateTime.now().plusDays(14));

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());

        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(target.getId(), profile.getId()).orElseThrow();
        Assertions.assertEquals(ProfileRole.ADMIN, access.getRole());
    }

    // F03-4 (a) kịch bản A: accept 1 lời mời role thấp hơn KHÔNG được hạ ProfileAccess đang có.
    // Trước khi vá, upsertProfileAccess luôn setRole() -> accept W2 (MEMBER) sau W1 (ADMIN) hạ
    // ProfileAccess từ ADMIN về USER, ngược hẳn với upsertProfileAccess của E2 (cố ý không hạ cấp).
    @Test
    void acceptInvitation_lowerRoleAfterHigherRole_doesNotDowngradeProfileAccess() throws Exception {
        User inviter = newUser("f034a_inviter");
        User target = newUser("f034a_target");
        Profile profile = profileRepository.save(Profile.builder().name("F034aProfile").build());
        Workspace ws1 = newActiveWorkspace("F034aWs1", profile.getId());
        Workspace ws2 = newActiveWorkspace("F034aWs2", profile.getId());
        WorkspaceInvitation adminInvite = newPendingInvitation(ws1, target, inviter, WorkspaceRole.ADMIN, LocalDateTime.now().plusDays(14));
        WorkspaceInvitation memberInvite = newPendingInvitation(ws2, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));

        mockMvc.perform(post("/api/v1/invitations/" + adminInvite.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());
        Assertions.assertEquals(ProfileRole.ADMIN,
                profileAccessRepository.findByUserIdAndProfileId(target.getId(), profile.getId()).orElseThrow().getRole());

        mockMvc.perform(post("/api/v1/invitations/" + memberInvite.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());

        // ProfileAccess giữ nguyên ADMIN, không bị lời mời MEMBER ghi đè về USER.
        Assertions.assertEquals(ProfileRole.ADMIN,
                profileAccessRepository.findByUserIdAndProfileId(target.getId(), profile.getId()).orElseThrow().getRole());
    }

    // F03-4 (a) kịch bản B: accept 1 lời mời cũ không được hạ WorkspaceMember đang là OWNER duy nhất
    // -> workspace còn 0 OWNER mà không hề chạm vào ensureNotLastOwner.
    @Test
    void acceptInvitation_staleInvitationDoesNotDemoteExistingOwnerMembership() throws Exception {
        User inviter = newUser("f034b_inviter");
        User target = newUser("f034b_target");
        Profile profile = profileRepository.save(Profile.builder().name("F034bProfile").build());
        Workspace workspace = newActiveWorkspace("F034bWs", profile.getId());
        // Lời mời MEMBER tạo lúc target còn ngoài Profile.
        WorkspaceInvitation staleInvite = newPendingInvitation(workspace, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));
        // Sau đó target vào Profile bằng đường khác và được đặt làm OWNER duy nhất của workspace.
        profileAccessRepository.save(ProfileAccess.builder().userId(target.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(target.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(post("/api/v1/invitations/" + staleInvite.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());

        Assertions.assertEquals(WorkspaceRole.OWNER,
                workspaceMemberRepository.findByUserIdAndWorkspaceId(target.getId(), workspace.getId()).orElseThrow().getRole());
        Assertions.assertEquals(1, workspaceMemberRepository.countByWorkspaceIdAndRole(workspace.getId(), WorkspaceRole.OWNER));
    }

    // C1 bước 3: đã ACCEPTED trước đó -> gọi accept lần 2 nhận INVITATION_ALREADY_PROCESSED, không phải idempotent no-op.
    @Test
    void acceptInvitation_alreadyAccepted_returnsAlreadyProcessed() throws Exception {
        User inviter = newUser("c1_dup_inviter");
        User target = newUser("c1_dup_target");
        Profile profile = profileRepository.save(Profile.builder().name("C1DupProfile").build());
        Workspace workspace = newActiveWorkspace("C1DupWs", profile.getId());
        WorkspaceInvitation invitation = newPendingInvitation(workspace, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1113));
    }

    // F0 lazy-check: expiresAt đã qua, status DB vẫn PENDING -> accept lazy-write EXPIRED + trả lỗi rõ ràng.
    @Test
    void acceptInvitation_expired_lazyWritesExpiredAndRejects() throws Exception {
        User inviter = newUser("c1_exp_inviter");
        User target = newUser("c1_exp_target");
        Profile profile = profileRepository.save(Profile.builder().name("C1ExpProfile").build());
        Workspace workspace = newActiveWorkspace("C1ExpWs", profile.getId());
        WorkspaceInvitation invitation = newPendingInvitation(workspace, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().minusDays(1));

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1114));

        Assertions.assertEquals(InvitationStatus.EXPIRED, workspaceInvitationRepository.findById(invitation.getId()).orElseThrow().getStatus());
        Assertions.assertFalse(workspaceMemberRepository.existsByUserIdAndWorkspaceId(target.getId(), workspace.getId()));
    }

    // C1 bước 5: target đang là CLIENT của Profile -> chặn accept, KHÔNG tạo membership; xác nhận
    // @Transactional rollback CAS write ở bước 4 (invitation vẫn PENDING sau khi lỗi, không kẹt ACCEPTED).
    @Test
    void acceptInvitation_targetIsClientOfProfile_isRejectedAndRollsBack() throws Exception {
        User inviter = newUser("c1_client_inviter");
        User target = newUser("c1_client_target");
        Profile profile = profileRepository.save(Profile.builder().name("C1ClientProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(target.getId()).profileId(profile.getId()).role(ProfileRole.CLIENT).build());
        Workspace workspace = newActiveWorkspace("C1ClientWs", profile.getId());
        WorkspaceInvitation invitation = newPendingInvitation(workspace, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1115));

        Assertions.assertEquals(InvitationStatus.PENDING, workspaceInvitationRepository.findById(invitation.getId()).orElseThrow().getStatus());
        Assertions.assertFalse(workspaceMemberRepository.existsByUserIdAndWorkspaceId(target.getId(), workspace.getId()));
    }

    // C1 bước 5: workspace đã soft-delete sau khi invitation được tạo -> chặn accept (WORKSPACE_NOT_ACTIVE),
    // invitation rollback về PENDING (không kẹt ACCEPTED cho 1 workspace không còn hoạt động).
    @Test
    void acceptInvitation_workspaceSoftDeletedAfterInvite_isRejectedAndRollsBack() throws Exception {
        User inviter = newUser("c1_ws_inviter");
        User target = newUser("c1_ws_target");
        Profile profile = profileRepository.save(Profile.builder().name("C1WsProfile").build());
        Workspace workspace = newActiveWorkspace("C1WsWs", profile.getId());
        WorkspaceInvitation invitation = newPendingInvitation(workspace, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));

        workspace.setStatus(WorkspaceStatus.SOFT_DELETED);
        workspace.setDeletedAt(LocalDateTime.now());
        workspace.setHardDeleteAfter(LocalDateTime.now().plusDays(30));
        workspaceRepository.save(workspace);

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1109));

        Assertions.assertEquals(InvitationStatus.PENDING, workspaceInvitationRepository.findById(invitation.getId()).orElseThrow().getStatus());
        Assertions.assertFalse(workspaceMemberRepository.existsByUserIdAndWorkspaceId(target.getId(), workspace.getId()));
    }

    // C1 bước 2 (probe pattern / IDOR): invitation thật nhưng thuộc user khác vs id ngẫu nhiên ->
    // phản hồi byte-identical (INVITATION_NOT_FOUND, không phân biệt "tồn tại nhưng không phải của bạn").
    @Test
    void acceptInvitation_foreignInvitationVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User inviter = newUser("c1_idor_inviter");
        User owner = newUser("c1_idor_owner");
        User intruder = newUser("c1_idor_intruder");
        Profile profile = profileRepository.save(Profile.builder().name("C1IdorProfile").build());
        Workspace workspace = newActiveWorkspace("C1IdorWs", profile.getId());
        WorkspaceInvitation invitation = newPendingInvitation(workspace, owner, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));

        var realResult = mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isNotFound())
                .andReturn();

        var randomResult = mockMvc.perform(post("/api/v1/invitations/" + UUID.randomUUID() + "/accept")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isNotFound())
                .andReturn();

        Assertions.assertEquals(
                realResult.getResponse().getContentAsString(),
                randomResult.getResponse().getContentAsString());
        // Không bị ảnh hưởng: invitation của owner vẫn PENDING, intruder không được thêm vào workspace.
        Assertions.assertEquals(InvitationStatus.PENDING, workspaceInvitationRepository.findById(invitation.getId()).orElseThrow().getStatus());
    }

    // CAS kỹ thuật mới (C1 bước 4) — gọi trực tiếp casUpdateStatus 2 lần trên cùng 1 row PENDING,
    // mô phỏng 2 request đồng thời: lần đầu rowcount=1 (thắng), lần 2 rowcount=0 (thua, đã bị đổi status).
    // @Transactional bắt buộc ở đây (khác mọi test khác trong file, chạy qua MockMvc/HTTP tự mở transaction
    // riêng trong service layer): gọi @Modifying query trực tiếp từ test cần 1 transaction bao ngoài,
    // nếu không Hibernate ném TransactionRequiredException ngay lập tức.
    @Test
    @Transactional
    void casUpdateStatus_calledTwiceOnSamePendingRow_onlyFirstCallSucceeds() {
        User inviter = newUser("c1_cas_inviter");
        User target = newUser("c1_cas_target");
        Profile profile = profileRepository.save(Profile.builder().name("C1CasProfile").build());
        Workspace workspace = newActiveWorkspace("C1CasWs", profile.getId());
        WorkspaceInvitation invitation = newPendingInvitation(workspace, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));

        int first = workspaceInvitationRepository.casUpdateStatus(
                invitation.getId(), InvitationStatus.PENDING, InvitationStatus.ACCEPTED, LocalDateTime.now());
        int second = workspaceInvitationRepository.casUpdateStatus(
                invitation.getId(), InvitationStatus.PENDING, InvitationStatus.ACCEPTED, LocalDateTime.now());

        Assertions.assertEquals(1, first);
        Assertions.assertEquals(0, second);
        Assertions.assertEquals(InvitationStatus.ACCEPTED, workspaceInvitationRepository.findById(invitation.getId()).orElseThrow().getStatus());
    }

    // C2: decline hợp lệ -> status DECLINED, không tạo WorkspaceMember/ProfileAccess nào.
    @Test
    void declineInvitation_pending_setsDeclinedAndCreatesNoMembership() throws Exception {
        User inviter = newUser("c2_ok_inviter");
        User target = newUser("c2_ok_target");
        Profile profile = profileRepository.save(Profile.builder().name("C2OkProfile").build());
        Workspace workspace = newActiveWorkspace("C2OkWs", profile.getId());
        WorkspaceInvitation invitation = newPendingInvitation(workspace, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/decline")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());

        Assertions.assertEquals(InvitationStatus.DECLINED, workspaceInvitationRepository.findById(invitation.getId()).orElseThrow().getStatus());
        Assertions.assertFalse(workspaceMemberRepository.existsByUserIdAndWorkspaceId(target.getId(), workspace.getId()));
        Assertions.assertFalse(profileAccessRepository.existsByUserIdAndProfileId(target.getId(), profile.getId()));
    }

    // C2: gọi decline lần 2 sau khi đã DECLINED -> INVITATION_ALREADY_PROCESSED, không phải idempotent no-op.
    @Test
    void declineInvitation_calledTwice_secondCallReturnsAlreadyProcessed() throws Exception {
        User inviter = newUser("c2_dup_inviter");
        User target = newUser("c2_dup_target");
        Profile profile = profileRepository.save(Profile.builder().name("C2DupProfile").build());
        Workspace workspace = newActiveWorkspace("C2DupWs", profile.getId());
        WorkspaceInvitation invitation = newPendingInvitation(workspace, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/decline")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/decline")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1113));
    }

    // G6: C2 — cùng probe pattern IDOR như C1's accept test: invitation thật nhưng thuộc user khác vs
    // id ngẫu nhiên -> response byte-identical (INVITATION_NOT_FOUND).
    @Test
    void declineInvitation_foreignInvitationVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User inviter = newUser("c2_idor_inviter");
        User owner = newUser("c2_idor_owner");
        User intruder = newUser("c2_idor_intruder");
        Profile profile = profileRepository.save(Profile.builder().name("C2IdorProfile").build());
        Workspace workspace = newActiveWorkspace("C2IdorWs", profile.getId());
        WorkspaceInvitation invitation = newPendingInvitation(workspace, owner, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));

        var realResult = mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/decline")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isNotFound())
                .andReturn();

        var randomResult = mockMvc.perform(post("/api/v1/invitations/" + UUID.randomUUID() + "/decline")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isNotFound())
                .andReturn();

        Assertions.assertEquals(
                realResult.getResponse().getContentAsString(),
                randomResult.getResponse().getContentAsString());
        Assertions.assertEquals(InvitationStatus.PENDING, workspaceInvitationRepository.findById(invitation.getId()).orElseThrow().getStatus());
    }

    // C3: chỉ liệt kê invitation PENDING và CHƯA hết hạn — loại trừ ACCEPTED và EXPIRED.
    @Test
    void getMyPendingInvitations_excludesProcessedAndExpired() throws Exception {
        User inviter = newUser("c3_inviter");
        User target = newUser("c3_target");
        Profile profile = profileRepository.save(Profile.builder().name("C3Profile").build());
        Workspace ws1 = newActiveWorkspace("C3Ws1", profile.getId());
        Workspace ws2 = newActiveWorkspace("C3Ws2", profile.getId());
        Workspace ws3 = newActiveWorkspace("C3Ws3", profile.getId());

        WorkspaceInvitation pending1 = newPendingInvitation(ws1, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));
        newPendingInvitation(ws2, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().minusHours(1)); // hết hạn -> loại
        WorkspaceInvitation accepted = newPendingInvitation(ws3, target, inviter, WorkspaceRole.MEMBER, LocalDateTime.now().plusDays(14));
        accepted.setStatus(InvitationStatus.ACCEPTED);
        workspaceInvitationRepository.save(accepted); // đã xử lý -> loại

        mockMvc.perform(get("/api/v1/invitations/me")
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(pending1.getId()));
    }
}
