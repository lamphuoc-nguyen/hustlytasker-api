package xyz.hustlytasker.tenant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.tenant.entity.*;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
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

public class WorkspaceCrudIntegrationTest extends AbstractIntegrationTest {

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
    private xyz.hustlytasker.portal.repository.AuditLogRepository auditLogRepository;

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

    // D1: OWNER/ADMIN of Profile can create a Workspace, auto-granted WorkspaceMember(OWNER).
    @Test
    void createWorkspace_asProfileOwner_succeedsAndGrantsOwnerMembership() throws Exception {
        User owner = newUser("d1_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D1Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());

        var result = mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content("{\"name\":\"Thang 1/2026\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Thang 1/2026"))
                .andReturn();

        String workspaceId = result.getResponse().getContentAsString().split("\"id\":\"")[1].split("\"")[0];
        var member = workspaceMemberRepository.findByUserIdAndWorkspaceId(owner.getId(), workspaceId);
        org.junit.jupiter.api.Assertions.assertTrue(member.isPresent());
        org.junit.jupiter.api.Assertions.assertEquals(WorkspaceRole.OWNER, member.get().getRole());
    }

    // #4 fix: DB-level partial unique index (profileId, name) WHERE status=ACTIVE (V4 migration) rejects
    // a second ACTIVE workspace with the same name in the same Profile, even without an app-level pre-check.
    @Test
    void createWorkspace_duplicateActiveNameInProfile_isRejected() throws Exception {
        User owner = newUser("d1_dup_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D1DupProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());

        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content("{\"name\":\"Duplicate\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content("{\"name\":\"Duplicate\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1107));
    }

    // D1 + D6: plain USER role in Profile (below ADMIN) cannot create a Workspace -> generic 403.
    @Test
    void createWorkspace_asProfileMember_returnsForbidden() throws Exception {
        User member = newUser("d1_member_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D1MemberProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(member.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());

        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .with(csrf())
                        .header("Authorization", bearerFor(member))
                        .contentType("application/json")
                        .content("{\"name\":\"Nope\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));
    }

    // D2: any WorkspaceMember (MEMBER+) can list members; non-member gets generic 403 same as random UUID.
    @Test
    void getMembers_nonMember_returnsSameGenericForbiddenAsRandomUuid() throws Exception {
        User outsider = newUser("d2_outsider_" + UUID.randomUUID());
        User owner = newUser("d2_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D2Profile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("D2Ws").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        var realResult = mockMvc.perform(get("/api/v1/workspaces/" + workspace.getId() + "/members")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(get("/api/v1/workspaces/" + UUID.randomUUID() + "/members")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andReturn();

        org.junit.jupiter.api.Assertions.assertEquals(
                realResult.getResponse().getContentAsString(),
                randomResult.getResponse().getContentAsString());
    }

    // D3 + D5 + F1: OWNER soft-deletes a workspace -> disappears from switcher (B3) but appears in trash (D5).
    @Test
    void deleteWorkspace_asOwner_movesToTrashAndOutOfSwitcher() throws Exception {
        User owner = newUser("d3_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D3Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("D3Ws").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/trash")
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(workspace.getId()))
                .andExpect(jsonPath("$.data[0].status").value("SOFT_DELETED"));
    }

    // BUG-S2-011: creating, deleting and restoring a folder each leave a row in the activity log.
    @Test
    void createDeleteRestore_eachWriteAnActivityLogRow() throws Exception {
        User owner = newUser("s2_011_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("S2011Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());

        var result = mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content("{\"name\":\"Audit folder\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String workspaceId = result.getResponse().getContentAsString().split("\"id\":\"")[1].split("\"")[0];

        mockMvc.perform(delete("/api/v1/workspaces/" + workspaceId)
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/workspaces/" + workspaceId + "/restore")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        org.junit.jupiter.api.Assertions.assertEquals(
                java.util.List.of("workspace.created", "workspace.restored", "workspace.soft_deleted"),
                auditLogRepository.findDistinctActionsByWorkspaceId(workspaceId));
    }

    // D3 + D6: MEMBER role cannot delete -> generic 403.
    @Test
    void deleteWorkspace_asMember_returnsForbidden() throws Exception {
        User owner = newUser("d3b_owner_" + UUID.randomUUID());
        User member = newUser("d3b_member_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D3bProfile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("D3bWs").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(member.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());

        mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));

        Workspace unchanged = workspaceRepository.findById(workspace.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals(WorkspaceStatus.ACTIVE, unchanged.getStatus());
    }

    // D4: OWNER restores within the 30-day window -> back to ACTIVE, gone from trash, back in switcher.
    @Test
    void restoreWorkspace_withinWindow_succeeds() throws Exception {
        User owner = newUser("d4_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D4Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("D4Ws").profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(LocalDateTime.now().minusDays(1))
                .hardDeleteAfter(LocalDateTime.now().plusDays(29))
                .build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/restore")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        Workspace restored = workspaceRepository.findById(workspace.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals(WorkspaceStatus.ACTIVE, restored.getStatus());
        org.junit.jupiter.api.Assertions.assertNull(restored.getDeletedAt());
        org.junit.jupiter.api.Assertions.assertNull(restored.getHardDeleteAfter());
    }

    // F02-1: V4 cố ý cho phép tái dùng tên của workspace trong thùng rác, nhưng restore đẩy dòng cũ
    // TRỞ LẠI tập ACTIVE nơi tên đó đã bị chiếm -> vi phạm partial unique index. Trước khi vá,
    // không ai catch DataIntegrityViolationException nên đây là HTTP 500 tái hiện được.
    @Test
    void restoreWorkspace_nameReusedByAnotherActiveWorkspace_returnsBusinessErrorNot500() throws Exception {
        User owner = newUser("f021_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("F021Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());

        // 1. Tạo workspace "Tháng 8/2026".
        var created = mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content("{\"name\":\"Tháng 8/2026\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String firstWorkspaceId = created.getResponse().getContentAsString().split("\"id\":\"")[1].split("\"")[0];

        // 2. Soft-delete -> partial index loại dòng này ra khỏi tập ACTIVE.
        mockMvc.perform(delete("/api/v1/workspaces/" + firstWorkspaceId)
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());

        // 3. Tạo lại workspace TRÙNG TÊN -> hợp lệ đúng theo thiết kế V4.
        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content("{\"name\":\"Tháng 8/2026\"}"))
                .andExpect(status().isOk());

        // 4. Restore dòng cũ -> phải là lỗi nghiệp vụ rõ ràng (1107), tuyệt đối không phải 500.
        mockMvc.perform(post("/api/v1/workspaces/" + firstWorkspaceId + "/restore")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1107));

        Workspace stillDeleted = workspaceRepository.findById(firstWorkspaceId).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals(WorkspaceStatus.SOFT_DELETED, stillDeleted.getStatus());
    }

    // F02-3: trần 10 Workspace ACTIVE/Profile trước đây chỉ enforce ở rollover — chạm trần rồi chỉ
    // cần chuyển sang endpoint create là tạo tiếp được.
    @Test
    void createWorkspace_ownedActiveLimitReached_isRejected() throws Exception {
        User owner = newUser("f023_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("F023Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());

        for (int i = 0; i < xyz.hustlytasker.tenant.util.WorkspaceLimitGuard.MAX_OWNED_ACTIVE_WORKSPACES_PER_PROFILE; i++) {
            Workspace ws = workspaceRepository.save(Workspace.builder()
                    .name("F023Ws" + i).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
            workspaceMemberRepository.save(WorkspaceMember.builder()
                    .userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());
        }

        mockMvc.perform(post("/api/v1/profiles/" + profile.getId() + "/workspaces")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner))
                        .contentType("application/json")
                        .content("{\"name\":\"F023Overflow\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1108));
    }

    // D4: restore attempted after the 30-day window has expired -> rejected, stays SOFT_DELETED.
    @Test
    void restoreWorkspace_afterWindowExpired_isRejected() throws Exception {
        User owner = newUser("d4b_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D4bProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("D4bWs").profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(LocalDateTime.now().minusDays(31))
                .hardDeleteAfter(LocalDateTime.now().minusDays(1))
                .build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/restore")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1105));

        Workspace unchanged = workspaceRepository.findById(workspace.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals(WorkspaceStatus.SOFT_DELETED, unchanged.getStatus());
    }

    // ⚠️ LUẬT NÀY ĐÃ ĐỔI 2026-09-05 (P6 H9, chủ dự án chốt `Q7`/`P6-22`).
    //
    // Luật CŨ (F02 D5): "chỉ Profile OWNER thấy thùng rác Workspace; ADMIN của cùng Profile bị 403".
    // Luật MỚI: thùng rác Workspace theo quyền sở hữu WORKSPACE — caller thấy đúng những workspace mình
    // là WorkspaceRole.OWNER, tức đúng những cái `restoreWorkspace` cho phép mình khôi phục.
    //
    // Vì sao đổi: `deleteWorkspace`/`restoreWorkspace` vốn đòi WorkspaceRole.OWNER, còn đường LIỆT KÊ này
    // đòi ProfileRole.OWNER — hai vai không bao nhau, nên người xoá được thì không nhìn thấy còn người
    // nhìn thấy thì không khôi phục được (`P6-22`).
    //
    // Test này đã được CHẠY và THẤY ĐỎ (`expected:<403> but was:<200>`) trước khi viết lại — không sửa mù
    // một test đang ghim hành vi đã ship. Nay nó ghim luật mới: không sở hữu workspace nào thì danh sách
    // RỖNG (200), không phải 403 — vì tới đây caller đã chứng minh có quyền vào Profile.
    @Test
    void getWorkspaceTrash_asProfileAdminOwningNoWorkspace_returnsEmptyList() throws Exception {
        User admin = newUser("d5_admin_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D5Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        // Một workspace trong thùng rác mà admin này KHÔNG sở hữu — nó phải không hiện ra.
        workspaceRepository.saveAndFlush(Workspace.builder()
                .name("D5Trashed").profileId(profile.getId()).status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(LocalDateTime.now().minusDays(1)).build());

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/trash")
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
    }

    // Nửa còn lại của luật mới: người KHÔNG có quyền vào Profile vẫn bị 403 generic (chặn dò profileId).
    @Test
    void getWorkspaceTrash_withNoAccessToTheProfile_returnsForbidden() throws Exception {
        User outsider = newUser("d5_outsider_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("D5Outsider").build());

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces/trash")
                        .header("Authorization", bearerFor(outsider)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));
    }

    // G6: D1 - real-but-foreign profileId vs. random UUID -> byte-identical generic response.
    @Test
    void createWorkspace_foreignProfileVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("g6_d1_intruder_" + UUID.randomUUID());
        User owner = newUser("g6_d1_owner_" + UUID.randomUUID());
        Profile realProfile = profileRepository.save(Profile.builder().name("G6D1Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(realProfile.getId()).role(ProfileRole.OWNER).build());

        var realResult = mockMvc.perform(post("/api/v1/profiles/" + realProfile.getId() + "/workspaces")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder))
                        .contentType("application/json")
                        .content("{\"name\":\"X\"}"))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(post("/api/v1/profiles/" + UUID.randomUUID() + "/workspaces")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder))
                        .contentType("application/json")
                        .content("{\"name\":\"X\"}"))
                .andExpect(status().isForbidden())
                .andReturn();

        org.junit.jupiter.api.Assertions.assertEquals(
                realResult.getResponse().getContentAsString(),
                randomResult.getResponse().getContentAsString());
    }

    // G6: D3 - real-but-foreign workspaceId vs. random UUID -> byte-identical generic response.
    @Test
    void deleteWorkspace_foreignWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("g6_d3_intruder_" + UUID.randomUUID());
        User owner = newUser("g6_d3_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("G6D3Profile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("G6D3Ws").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        var realResult = mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId())
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(delete("/api/v1/workspaces/" + UUID.randomUUID())
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        org.junit.jupiter.api.Assertions.assertEquals(
                realResult.getResponse().getContentAsString(),
                randomResult.getResponse().getContentAsString());
    }

    // G6: D4 - real-but-foreign workspaceId vs. random UUID -> byte-identical generic response.
    @Test
    void restoreWorkspace_foreignWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("g6_d4_intruder_" + UUID.randomUUID());
        User owner = newUser("g6_d4_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("G6D4Profile").build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("G6D4Ws").profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(LocalDateTime.now().minusDays(1))
                .hardDeleteAfter(LocalDateTime.now().plusDays(29))
                .build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());

        var realResult = mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/restore")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(post("/api/v1/workspaces/" + UUID.randomUUID() + "/restore")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        org.junit.jupiter.api.Assertions.assertEquals(
                realResult.getResponse().getContentAsString(),
                randomResult.getResponse().getContentAsString());
    }

    // G6: D5 - real-but-foreign profileId vs. random UUID -> byte-identical generic response.
    @Test
    void getWorkspaceTrash_foreignProfileVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("g6_d5_intruder_" + UUID.randomUUID());
        User owner = newUser("g6_d5_owner_" + UUID.randomUUID());
        Profile realProfile = profileRepository.save(Profile.builder().name("G6D5Profile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(realProfile.getId()).role(ProfileRole.OWNER).build());

        var realResult = mockMvc.perform(get("/api/v1/profiles/" + realProfile.getId() + "/workspaces/trash")
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(get("/api/v1/profiles/" + UUID.randomUUID() + "/workspaces/trash")
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        org.junit.jupiter.api.Assertions.assertEquals(
                realResult.getResponse().getContentAsString(),
                randomResult.getResponse().getContentAsString());
    }

    // G1: Profile-create rate limit rejects once per-user hourly cap is exceeded.
    @Test
    void createProfile_exceedsRateLimit_returnsTooManyRequests() throws Exception {
        User user = newUser("g1_profile_" + UUID.randomUUID());

        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/api/v1/profiles")
                            .with(csrf())
                            .header("Authorization", bearerFor(user))
                            .contentType("application/json")
                            .content("{\"name\":\"P" + i + "\"}"))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(post("/api/v1/profiles")
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .contentType("application/json")
                        .content("{\"name\":\"Overflow\"}"))
                .andExpect(status().isTooManyRequests());
    }
}
