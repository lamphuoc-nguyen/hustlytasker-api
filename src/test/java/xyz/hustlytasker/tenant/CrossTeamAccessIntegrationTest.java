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
import xyz.hustlytasker.tenant.repository.ProfileAccessRequestRepository;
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

// Giai đoạn E: cross-team access request (E1), approve/reject (E2/E3), revoke (E4), pending roster (E5).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
public class CrossTeamAccessIntegrationTest {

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
    private ProfileAccessRequestRepository profileAccessRequestRepository;

    @Autowired
    private WorkspaceRepository workspaceRepository;

    @Autowired
    private WorkspaceMemberRepository workspaceMemberRepository;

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

    private Profile newProfile(String name) {
        return profileRepository.save(Profile.builder().name(name).build());
    }

    private void grantProfileAccess(String userId, String profileId, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(userId).profileId(profileId).role(role).build());
    }

    private Workspace newWorkspace(String name, String profileId) {
        return workspaceRepository.save(Workspace.builder().name(name).profileId(profileId).status(WorkspaceStatus.ACTIVE).build());
    }

    private void addMember(String userId, String workspaceId, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(userId).workspaceId(workspaceId).role(role).build());
    }

    // E1: caller who is OWNER of their own (origin) Profile can request access into a different Profile.
    @Test
    void requestCrossTeamAccess_asOriginOwner_createsPendingRequest() throws Exception {
        User caller = newUser("e1_owner_" + UUID.randomUUID());
        Profile origin = newProfile("E1OriginProfile");
        Profile target = newProfile("E1TargetProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.OWNER);

        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.targetProfileId").value(target.getId()));

        var stored = profileAccessRequestRepository.findByUserIdAndTargetProfileId(caller.getId(), target.getId()).orElseThrow();
        assertEquals(AccessRequestStatus.PENDING, stored.getStatus());
    }

    // E1 + E6: a plain USER (not OWNER/ADMIN anywhere) cannot request cross-team access -> generic 403.
    @Test
    void requestCrossTeamAccess_asPlainUser_returnsForbidden() throws Exception {
        User caller = newUser("e1b_user_" + UUID.randomUUID());
        Profile origin = newProfile("E1bOriginProfile");
        Profile target = newProfile("E1bTargetProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.USER);

        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1120));
    }

    // E1: a second request while the first is still PENDING is rejected as a duplicate.
    @Test
    void requestCrossTeamAccess_duplicatePending_isRejected() throws Exception {
        User caller = newUser("e1c_owner_" + UUID.randomUUID());
        Profile origin = newProfile("E1cOriginProfile");
        Profile target = newProfile("E1cTargetProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.OWNER);

        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1118));
    }

    // E1: exceeding the 5-pending-request limit is rejected.
    @Test
    void requestCrossTeamAccess_exceedsPendingLimit_isRejected() throws Exception {
        User caller = newUser("e1d_owner_" + UUID.randomUUID());
        Profile origin = newProfile("E1dOriginProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.OWNER);

        for (int i = 0; i < 5; i++) {
            Profile target = newProfile("E1dTargetProfile" + i);
            mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                            .with(csrf())
                            .header("Authorization", bearerFor(caller)))
                    .andExpect(status().isOk());
        }

        Profile overflow = newProfile("E1dOverflowProfile");
        mockMvc.perform(post("/api/v1/profiles/" + overflow.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1119));
    }

    // E1's documented bug fix: request -> REJECTED (via E3) -> re-request for the same targetProfileId
    // must succeed (update-in-place back to PENDING), not 500 on the unique (userId, targetProfileId) index.
    @Test
    void requestCrossTeamAccess_afterPriorRejection_updatesInPlaceAndSucceeds() throws Exception {
        User caller = newUser("e1e_owner_" + UUID.randomUUID());
        User targetOwner = newUser("e1e_target_owner_" + UUID.randomUUID());
        Profile origin = newProfile("E1eOriginProfile");
        Profile target = newProfile("E1eTargetProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.OWNER);
        grantProfileAccess(targetOwner.getId(), target.getId(), ProfileRole.OWNER);

        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk());

        String requestId = profileAccessRequestRepository.findByUserIdAndTargetProfileId(caller.getId(), target.getId()).orElseThrow().getId();

        mockMvc.perform(post("/api/v1/cross-team-requests/" + requestId + "/reject")
                        .with(csrf())
                        .header("Authorization", bearerFor(targetOwner)))
                .andExpect(status().isOk());

        // Re-request for the exact same pair -> must succeed (2xx), not a 500 from a unique-index violation.
        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING"));

        var stored = profileAccessRequestRepository.findByUserIdAndTargetProfileId(caller.getId(), target.getId()).orElseThrow();
        assertEquals(AccessRequestStatus.PENDING, stored.getStatus());
        assertNull(stored.getApprovedById());
    }

    // E2: approver (OWNER/ADMIN of the TARGET Profile, not the origin) can approve -> ProfileAccess granted.
    @Test
    void approveCrossTeamAccess_asTargetAdmin_grantsProfileAccess() throws Exception {
        User caller = newUser("e2_owner_" + UUID.randomUUID());
        User approver = newUser("e2_target_admin_" + UUID.randomUUID());
        Profile origin = newProfile("E2OriginProfile");
        Profile target = newProfile("E2TargetProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.OWNER);
        grantProfileAccess(approver.getId(), target.getId(), ProfileRole.ADMIN);

        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk());
        String requestId = profileAccessRequestRepository.findByUserIdAndTargetProfileId(caller.getId(), target.getId()).orElseThrow().getId();

        mockMvc.perform(post("/api/v1/cross-team-requests/" + requestId + "/approve")
                        .with(csrf())
                        .header("Authorization", bearerFor(approver)))
                .andExpect(status().isOk());

        var access = profileAccessRepository.findByUserIdAndProfileId(caller.getId(), target.getId()).orElseThrow();
        assertEquals(ProfileRole.USER, access.getRole());
        var request = profileAccessRequestRepository.findById(requestId).orElseThrow();
        assertEquals(AccessRequestStatus.APPROVED, request.getStatus());
        assertEquals(approver.getId(), request.getApprovedById());
    }

    // E2/E6: an OWNER/ADMIN of the origin Profile (not the target) cannot approve -> same generic error
    // as a nonexistent requestId (IDOR-safe).
    @Test
    void approveCrossTeamAccess_asOriginAdminNotTargetAdmin_returnsSameGenericErrorAsRandomUuid() throws Exception {
        User caller = newUser("e2b_owner_" + UUID.randomUUID());
        User originAdmin = newUser("e2b_origin_admin_" + UUID.randomUUID());
        Profile origin = newProfile("E2bOriginProfile");
        Profile target = newProfile("E2bTargetProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.OWNER);
        grantProfileAccess(originAdmin.getId(), origin.getId(), ProfileRole.ADMIN);

        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk());
        String requestId = profileAccessRequestRepository.findByUserIdAndTargetProfileId(caller.getId(), target.getId()).orElseThrow().getId();

        var realResult = mockMvc.perform(post("/api/v1/cross-team-requests/" + requestId + "/approve")
                        .with(csrf())
                        .header("Authorization", bearerFor(originAdmin)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1120))
                .andReturn();

        var randomResult = mockMvc.perform(post("/api/v1/cross-team-requests/" + UUID.randomUUID() + "/approve")
                        .with(csrf())
                        .header("Authorization", bearerFor(originAdmin)))
                .andExpect(status().isForbidden())
                .andReturn();

        assertEquals(realResult.getResponse().getContentAsString(), randomResult.getResponse().getContentAsString());

        var request = profileAccessRequestRepository.findById(requestId).orElseThrow();
        assertEquals(AccessRequestStatus.PENDING, request.getStatus());
    }

    // E3: target Profile's ADMIN can reject -> status REJECTED, no ProfileAccess created.
    @Test
    void rejectCrossTeamAccess_asTargetAdmin_marksRejectedWithoutGrantingAccess() throws Exception {
        User caller = newUser("e3_owner_" + UUID.randomUUID());
        User approver = newUser("e3_target_admin_" + UUID.randomUUID());
        Profile origin = newProfile("E3OriginProfile");
        Profile target = newProfile("E3TargetProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.OWNER);
        grantProfileAccess(approver.getId(), target.getId(), ProfileRole.ADMIN);

        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk());
        String requestId = profileAccessRequestRepository.findByUserIdAndTargetProfileId(caller.getId(), target.getId()).orElseThrow().getId();

        mockMvc.perform(post("/api/v1/cross-team-requests/" + requestId + "/reject")
                        .with(csrf())
                        .header("Authorization", bearerFor(approver)))
                .andExpect(status().isOk());

        var request = profileAccessRequestRepository.findById(requestId).orElseThrow();
        assertEquals(AccessRequestStatus.REJECTED, request.getStatus());
        assertTrue(profileAccessRepository.findByUserIdAndProfileId(caller.getId(), target.getId()).isEmpty());
    }

    // G6: E3 — same IDOR-generic principle as E2: a real requestId whose approver only has authority
    // on the ORIGIN Profile (not the target one) vs a random UUID -> byte-identical response.
    @Test
    void rejectCrossTeamAccess_asOriginAdminNotTargetAdmin_returnsSameGenericErrorAsRandomUuid() throws Exception {
        User caller = newUser("e3b_owner_" + UUID.randomUUID());
        User originAdmin = newUser("e3b_origin_admin_" + UUID.randomUUID());
        Profile origin = newProfile("E3bOriginProfile");
        Profile target = newProfile("E3bTargetProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.OWNER);
        grantProfileAccess(originAdmin.getId(), origin.getId(), ProfileRole.ADMIN);

        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk());
        String requestId = profileAccessRequestRepository.findByUserIdAndTargetProfileId(caller.getId(), target.getId()).orElseThrow().getId();

        var realResult = mockMvc.perform(post("/api/v1/cross-team-requests/" + requestId + "/reject")
                        .with(csrf())
                        .header("Authorization", bearerFor(originAdmin)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1120))
                .andReturn();

        var randomResult = mockMvc.perform(post("/api/v1/cross-team-requests/" + UUID.randomUUID() + "/reject")
                        .with(csrf())
                        .header("Authorization", bearerFor(originAdmin)))
                .andExpect(status().isForbidden())
                .andReturn();

        assertEquals(realResult.getResponse().getContentAsString(), randomResult.getResponse().getContentAsString());

        var request = profileAccessRequestRepository.findById(requestId).orElseThrow();
        assertEquals(AccessRequestStatus.PENDING, request.getStatus());
    }

    // E2: approving an already-processed request is rejected with a clear business error (not IDOR-generic).
    @Test
    void approveCrossTeamAccess_alreadyProcessed_isRejected() throws Exception {
        User caller = newUser("e2c_owner_" + UUID.randomUUID());
        User approver = newUser("e2c_target_admin_" + UUID.randomUUID());
        Profile origin = newProfile("E2cOriginProfile");
        Profile target = newProfile("E2cTargetProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.OWNER);
        grantProfileAccess(approver.getId(), target.getId(), ProfileRole.ADMIN);

        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk());
        String requestId = profileAccessRequestRepository.findByUserIdAndTargetProfileId(caller.getId(), target.getId()).orElseThrow().getId();

        mockMvc.perform(post("/api/v1/cross-team-requests/" + requestId + "/approve")
                        .with(csrf())
                        .header("Authorization", bearerFor(approver)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/cross-team-requests/" + requestId + "/approve")
                        .with(csrf())
                        .header("Authorization", bearerFor(approver)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1121));
    }

    // E4: OWNER of the target Profile can revoke a previously granted ProfileAccess.
    @Test
    void removeCrossTeamAccess_asProfileOwner_deletesProfileAccess() throws Exception {
        User owner = newUser("e4_owner_" + UUID.randomUUID());
        User grantedUser = newUser("e4_granted_" + UUID.randomUUID());
        Profile profile = newProfile("E4Profile");
        grantProfileAccess(owner.getId(), profile.getId(), ProfileRole.OWNER);
        grantProfileAccess(grantedUser.getId(), profile.getId(), ProfileRole.USER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId() + "/cross-team-access/" + grantedUser.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        assertTrue(profileAccessRepository.findByUserIdAndProfileId(grantedUser.getId(), profile.getId()).isEmpty());
    }

    // F03-2: Profile ADMIN tước quyền của Profile OWNER — trước khi vá, E4 chỉ verify caller ADMIN+
    // rồi delete thẳng, không hề so role caller vs target. Hệ quả: OWNER mất sạch quyền vào chính
    // Profile của mình và không endpoint nào trong F02/F03 cấp lại được ProfileRole.
    @Test
    void removeCrossTeamAccess_adminRemovingOwner_isBlocked() throws Exception {
        User owner = newUser("f032_owner_" + UUID.randomUUID());
        User admin = newUser("f032_admin_" + UUID.randomUUID());
        Profile profile = newProfile("F032Profile");
        grantProfileAccess(owner.getId(), profile.getId(), ProfileRole.OWNER);
        grantProfileAccess(admin.getId(), profile.getId(), ProfileRole.ADMIN);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId() + "/cross-team-access/" + owner.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1124));

        assertTrue(profileAccessRepository.findByUserIdAndProfileId(owner.getId(), profile.getId()).isPresent());
    }

    // F03-2: guard "OWNER cuối" ở cấp Profile, đối xứng với WORKSPACE_LAST_OWNER (1116) của D3.
    @Test
    void removeCrossTeamAccess_lastOwner_isBlocked() throws Exception {
        User owner = newUser("f032b_owner_" + UUID.randomUUID());
        Profile profile = newProfile("F032bProfile");
        grantProfileAccess(owner.getId(), profile.getId(), ProfileRole.OWNER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId() + "/cross-team-access/" + owner.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1123));

        assertTrue(profileAccessRepository.findByUserIdAndProfileId(owner.getId(), profile.getId()).isPresent());
    }

    // F03-2: guard rank cố ý dùng "cao hơn HẲN" — OWNER vẫn thao tác được lên OWNER khác, và khi đó
    // chỉ còn ensureNotLastOwner quyết định. Nếu chặn cả trường hợp bằng nhau thì guard OWNER-cuối
    // sẽ thành code chết.
    @Test
    void removeCrossTeamAccess_ownerRemovingAnotherOwner_succeeds() throws Exception {
        User owner1 = newUser("f032c_owner1_" + UUID.randomUUID());
        User owner2 = newUser("f032c_owner2_" + UUID.randomUUID());
        Profile profile = newProfile("F032cProfile");
        grantProfileAccess(owner1.getId(), profile.getId(), ProfileRole.OWNER);
        grantProfileAccess(owner2.getId(), profile.getId(), ProfileRole.OWNER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId() + "/cross-team-access/" + owner2.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(owner1)))
                .andExpect(status().isOk());

        assertTrue(profileAccessRepository.findByUserIdAndProfileId(owner2.getId(), profile.getId()).isEmpty());
    }

    // Audit 2026-09-12 (High): E4 chỉ xoá ProfileAccess, trong khi mọi guard workspace chỉ đọc WorkspaceMember —
    // người bị thu hồi vẫn vào mọi workspace của profile, không thời hạn. Workspace của profile KHÁC không được đụng.
    @Test
    void removeCrossTeamAccess_alsoRemovesTheUsersWorkspaceMembershipsInThatProfileOnly() throws Exception {
        User owner = newUser("rev_ws_owner_" + UUID.randomUUID());
        User grantedUser = newUser("rev_ws_granted_" + UUID.randomUUID());
        Profile profile = newProfile("RevWsProfile");
        Profile otherProfile = newProfile("RevWsOtherProfile");
        grantProfileAccess(owner.getId(), profile.getId(), ProfileRole.OWNER);
        grantProfileAccess(grantedUser.getId(), profile.getId(), ProfileRole.USER);
        Workspace wsA = newWorkspace("RevWsA", profile.getId());
        Workspace wsB = newWorkspace("RevWsB", profile.getId());
        Workspace wsOther = newWorkspace("RevWsOther", otherProfile.getId());
        addMember(owner.getId(), wsA.getId(), WorkspaceRole.OWNER);
        addMember(owner.getId(), wsB.getId(), WorkspaceRole.OWNER);
        addMember(grantedUser.getId(), wsA.getId(), WorkspaceRole.MEMBER);
        addMember(grantedUser.getId(), wsB.getId(), WorkspaceRole.ADMIN);
        addMember(grantedUser.getId(), wsOther.getId(), WorkspaceRole.MEMBER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId() + "/cross-team-access/" + grantedUser.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(grantedUser.getId(), wsA.getId()).isEmpty());
        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(grantedUser.getId(), wsB.getId()).isEmpty());
        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(grantedUser.getId(), wsOther.getId()).isPresent());
        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(owner.getId(), wsA.getId()).isPresent());

        mockMvc.perform(get("/api/v1/workspaces/" + wsA.getId() + "/members")
                        .header("Authorization", bearerFor(grantedUser)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    // Cùng bản vá: gỡ membership không được để lại workspace 0 OWNER (chỉ sửa tay được trong DB). Người bị thu hồi
    // đang là OWNER duy nhất của một workspace ⇒ chặn cả lượt, ProfileAccess lẫn membership còn nguyên.
    @Test
    void removeCrossTeamAccess_userIsSoleOwnerOfAWorkspaceInThatProfile_isBlocked() throws Exception {
        User owner = newUser("rev_so_owner_" + UUID.randomUUID());
        User grantedUser = newUser("rev_so_granted_" + UUID.randomUUID());
        Profile profile = newProfile("RevSoleOwnerProfile");
        grantProfileAccess(owner.getId(), profile.getId(), ProfileRole.OWNER);
        grantProfileAccess(grantedUser.getId(), profile.getId(), ProfileRole.USER);
        Workspace workspace = newWorkspace("RevSoleOwnerWs", profile.getId());
        addMember(grantedUser.getId(), workspace.getId(), WorkspaceRole.OWNER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId() + "/cross-team-access/" + grantedUser.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1116));

        assertTrue(profileAccessRepository.findByUserIdAndProfileId(grantedUser.getId(), profile.getId()).isPresent());
        assertTrue(workspaceMemberRepository.findByUserIdAndWorkspaceId(grantedUser.getId(), workspace.getId()).isPresent());
    }

    // F03-6: E1 với profileId không tồn tại phải trả đúng lỗi generic như E2/E3, không phải
    // PROFILE_NOT_FOUND (1101) — nếu không, bất kỳ user senior nào cũng dò được profileId có thật.
    @Test
    void requestCrossTeamAccess_nonExistentProfile_returnsSameGenericErrorAsUnauthorized() throws Exception {
        User caller = newUser("f036_owner_" + UUID.randomUUID());
        Profile origin = newProfile("F036OriginProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.OWNER);

        mockMvc.perform(post("/api/v1/profiles/" + UUID.randomUUID() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1120));
    }

    // E4: target has no ProfileAccess in this Profile -> clear 404 (caller already proved ADMIN+, not IDOR).
    @Test
    void removeCrossTeamAccess_targetNotAMember_returnsNotFound() throws Exception {
        User owner = newUser("e4b_owner_" + UUID.randomUUID());
        User stranger = newUser("e4b_stranger_" + UUID.randomUUID());
        Profile profile = newProfile("E4bProfile");
        grantProfileAccess(owner.getId(), profile.getId(), ProfileRole.OWNER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId() + "/cross-team-access/" + stranger.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1122));
    }

    // E4 + E6: a plain USER cannot revoke another member's access -> generic 403.
    @Test
    void removeCrossTeamAccess_asPlainUser_returnsForbidden() throws Exception {
        User caller = newUser("e4c_user_" + UUID.randomUUID());
        User grantedUser = newUser("e4c_granted_" + UUID.randomUUID());
        Profile profile = newProfile("E4cProfile");
        grantProfileAccess(caller.getId(), profile.getId(), ProfileRole.USER);
        grantProfileAccess(grantedUser.getId(), profile.getId(), ProfileRole.USER);

        mockMvc.perform(delete("/api/v1/profiles/" + profile.getId() + "/cross-team-access/" + grantedUser.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));
    }

    // G6: E4 — real-but-foreign profileId (caller has zero access there) vs random UUID -> byte-identical.
    @Test
    void removeCrossTeamAccess_foreignProfileVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("g6_e4_intruder_" + UUID.randomUUID());
        User owner = newUser("g6_e4_owner_" + UUID.randomUUID());
        User grantedUser = newUser("g6_e4_granted_" + UUID.randomUUID());
        Profile profile = newProfile("G6E4Profile");
        grantProfileAccess(owner.getId(), profile.getId(), ProfileRole.OWNER);
        grantProfileAccess(grantedUser.getId(), profile.getId(), ProfileRole.USER);

        var realResult = mockMvc.perform(delete("/api/v1/profiles/" + profile.getId() + "/cross-team-access/" + grantedUser.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(delete("/api/v1/profiles/" + UUID.randomUUID() + "/cross-team-access/" + grantedUser.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        assertEquals(realResult.getResponse().getContentAsString(), randomResult.getResponse().getContentAsString());
    }

    // E5: target Profile's ADMIN can list PENDING cross-team requests aimed at it.
    @Test
    void getPendingCrossTeamRequests_asTargetAdmin_listsPendingOnly() throws Exception {
        User caller = newUser("e5_owner_" + UUID.randomUUID());
        User approver = newUser("e5_target_admin_" + UUID.randomUUID());
        Profile origin = newProfile("E5OriginProfile");
        Profile target = newProfile("E5TargetProfile");
        grantProfileAccess(caller.getId(), origin.getId(), ProfileRole.OWNER);
        grantProfileAccess(approver.getId(), target.getId(), ProfileRole.ADMIN);

        mockMvc.perform(post("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .with(csrf())
                        .header("Authorization", bearerFor(caller)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .header("Authorization", bearerFor(approver)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].userId").value(caller.getId()))
                .andExpect(jsonPath("$.data[0].status").value("PENDING"))
                .andExpect(jsonPath("$.data[0].username").value(caller.getUsername()));
    }

    // E5 + E6: a non-member of the target Profile cannot list its pending cross-team requests -> generic 403.
    @Test
    void getPendingCrossTeamRequests_asOutsider_returnsForbidden() throws Exception {
        User outsider = newUser("e5b_outsider_" + UUID.randomUUID());
        Profile target = newProfile("E5bTargetProfile");

        mockMvc.perform(get("/api/v1/profiles/" + target.getId() + "/cross-team-requests")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));
    }
}
