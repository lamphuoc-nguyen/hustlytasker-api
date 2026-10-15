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
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.BillingProfileRequest;
import xyz.hustlytasker.finance.service.BillingProfileService;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.tenant.dto.request.InviteToWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.response.InviteToWorkspaceResponse;
import xyz.hustlytasker.tenant.entity.*;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileAccessRequestRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.CrossTeamAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceInvitationService;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import xyz.hustlytasker.tenant.util.ProfileMemberGuard;
import xyz.hustlytasker.tenant.util.WorkspaceMemberGuard;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AF Giai đoạn D (OPEN_ITEMS N48 (1)) — membership workspace/profile mà hệ cũ đang dùng còn Java chưa có endpoint.
 *
 * <p><b>D1 — đổi tên workspace</b> (D-AF-14, D-AF-15): Workspace ADMIN+, luật tên y như tạo ({@code @NotBlank} + tối đa 100),
 * trùng tên ACTIVE ⇒ 1107 (unique index partial V4 — tên của workspace trong thùng rác thì tự do), workspace không ACTIVE ⇒ 1109,
 * không đụng {@code cycleMonth/cycleYear}, audit {@code workspace.updated} đúng một dòng và không ghi khi tên không đổi.
 *
 * <p><b>D2 — đổi Profile role</b> (D-AF-13): chỉ Profile OWNER, chỉ ADMIN↔USER, không đụng OWNER/CLIENT/chính mình (1343), không
 * đụng {@code WorkspaceMember}; quyền ghi cấp profile (luật B) đi theo role mới.
 *
 * <p><b>D3 — chuyển quyền sở hữu profile</b> (Q-AF-2 (c), AF-12, D-AF-12): kéo theo mọi workspace chủ cũ đang là OWNER (kể cả thùng
 * rác), không đụng workspace của OWNER khác, không vướng trần 10, hai lượt song song chỉ một thắng.
 *
 * <p><b>D4</b> — không có endpoint mới: chuyển riêng một workspace bằng {@code changeMemberRole} hai bước. Test ghim hành vi ĐÃ CÓ
 * (xanh ngay trên code trước D) — không phải test đỏ-trước.
 *
 * <p><b>D5 — E4 gỡ khỏi profile</b>: xoá mọi hàng lời mời + request của người bị gỡ trong profile đó (unique V1 phủ mọi status —
 * để lại hàng ACCEPTED thì mời lại rồi accept va unique), và xoá {@code ProfileAccess} có điều kiện role vẫn là role vừa đọc (D-AF-16).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class MembershipAdminIntegrationTest {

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
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private BillingProfileService billingProfileService;
    @Autowired private WorkspaceInvitationService workspaceInvitationService;
    @Autowired private CrossTeamAccessService crossTeamAccessService;
    @Autowired private WorkspaceService workspaceService;
    @Autowired private WorkspaceInvitationRepository workspaceInvitationRepository;
    @Autowired private ProfileAccessRequestRepository profileAccessRequestRepository;
    @Autowired private DataSource dataSource;

    // =====================================================================================================
    // D1 — PATCH /api/v1/workspaces/{workspaceId}
    // =====================================================================================================

    @Test
    void aWorkspaceAdminRenamesTheWorkspaceKeepsItsCycleAndLeavesExactlyOneAuditRow() throws Exception {
        Fixture f = fixture("d1_ok");

        rename(f.admin(), f.workspace().getId(), "Renamed by admin")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(f.workspace().getId()))
                .andExpect(jsonPath("$.data.name").value("Renamed by admin"));

        Workspace after = workspaceRepository.findById(f.workspace().getId()).orElseThrow();
        assertEquals("Renamed by admin", after.getName());
        assertEquals(8, after.getCycleMonth(), "tên chỉ là hiển thị — cột chu kỳ là nguồn sự thật của rollover (D-AF-15)");
        assertEquals(2026, after.getCycleYear());
        assertEquals(1, auditRows("workspace.updated", f.workspace().getId()));
    }

    @Test
    void renamingToTheCurrentNameIsANoOpAndWritesNoAuditRow() throws Exception {
        Fixture f = fixture("d1_same");

        rename(f.owner(), f.workspace().getId(), f.workspace().getName())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value(f.workspace().getName()));

        assertEquals(0, auditRows("workspace.updated", f.workspace().getId()));
    }

    @Test
    void aWorkspaceMemberCannotRename() throws Exception {
        Fixture f = fixture("d1_member");

        rename(f.member(), f.workspace().getId(), "Hijacked")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));

        assertEquals(f.workspace().getName(), workspaceRepository.findById(f.workspace().getId()).orElseThrow().getName());
    }

    @Test
    void aForeignWorkspaceAndARandomIdGetTheSameGenericResponse() throws Exception {
        Fixture f = fixture("d1_idor");
        User intruder = newUser("d1_intruder");

        String real = rename(intruder, f.workspace().getId(), "X")
                .andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();
        String random = rename(intruder, UUID.randomUUID().toString(), "X")
                .andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();

        assertEquals(real, random);
        assertEquals(f.workspace().getName(), workspaceRepository.findById(f.workspace().getId()).orElseThrow().getName());
    }

    @Test
    void aNameHeldByAnotherActiveWorkspaceIsRejectedButANameInTheTrashIsFree() throws Exception {
        Fixture f = fixture("d1_dup");
        String taken = "Taken_" + UUID.randomUUID();
        String trashedName = "Trashed_" + UUID.randomUUID();
        workspaceRepository.saveAndFlush(Workspace.builder().name(taken).profileId(f.profile().getId())
                .status(WorkspaceStatus.ACTIVE).build());
        workspaceRepository.saveAndFlush(Workspace.builder().name(trashedName).profileId(f.profile().getId())
                .status(WorkspaceStatus.SOFT_DELETED).deletedAt(LocalDateTime.now().minusDays(1))
                .hardDeleteAfter(LocalDateTime.now().plusDays(29)).build());

        rename(f.owner(), f.workspace().getId(), taken)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1107));
        assertEquals(f.workspace().getName(), workspaceRepository.findById(f.workspace().getId()).orElseThrow().getName());

        rename(f.owner(), f.workspace().getId(), trashedName)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value(trashedName));
    }

    @Test
    void aWorkspaceInTheTrashCannotBeRenamed() throws Exception {
        Fixture f = fixture("d1_trash");
        Workspace ws = workspaceRepository.findById(f.workspace().getId()).orElseThrow();
        ws.setStatus(WorkspaceStatus.SOFT_DELETED);
        ws.setDeletedAt(LocalDateTime.now().minusDays(1));
        ws.setHardDeleteAfter(LocalDateTime.now().plusDays(29));
        workspaceRepository.saveAndFlush(ws);

        rename(f.owner(), ws.getId(), "Renamed in trash")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1109));
    }

    @Test
    void aBlankOrOverlongNameFailsValidationLikeCreate() throws Exception {
        Fixture f = fixture("d1_valid");

        rename(f.owner(), f.workspace().getId(), "   ").andExpect(status().isBadRequest());
        rename(f.owner(), f.workspace().getId(), "x".repeat(101)).andExpect(status().isBadRequest());
        rename(f.owner(), f.workspace().getId(), "x".repeat(100)).andExpect(status().isOk());
    }

    // =====================================================================================================
    // D2 — PATCH /api/v1/profiles/{profileId}/members/{userId}/role
    // =====================================================================================================

    @Test
    void theProfileOwnerPromotesAUserToAdminAndBackAndProfileLevelWritesFollowTheRole() throws Exception {
        Fixture f = fixture("d2_ok");
        String p = f.profile().getId();
        String a = f.admin().getId();
        String ws = f.workspace().getId();
        // R2: financial writes also require an explicit workspace Money grant, independent of the Profile role.
        xyz.hustlytasker.support.TestAccess.grant(new org.springframework.jdbc.core.JdbcTemplate(dataSource), ws, a, "VIEW_MONEY");

        changeProfileRole(f.owner(), p, a, "ADMIN").andExpect(status().isOk());
        assertEquals(ProfileRole.ADMIN, profileRole(a, p));
        assertDoesNotThrow(() -> billingProfileService.createBillingProfile(a, ws, billingRequest()),
                "Profile ADMIN ghi được dữ liệu cấp profile (luật B / N46)");
        assertEquals(WorkspaceRole.ADMIN, workspaceRole(a, ws), "đổi Profile role không đụng WorkspaceMember (D-AF-13, AF-5)");

        changeProfileRole(f.owner(), p, a, "USER").andExpect(status().isOk());
        assertEquals(ProfileRole.USER, profileRole(a, p));
        AppException denied = assertThrows(AppException.class,
                () -> billingProfileService.createBillingProfile(a, ws, billingRequest()));
        assertEquals(ErrorCode.PROFILE_ACCESS_DENIED, denied.getErrorCode());

        assertEquals(2, auditRows("profile.role_changed", p));
    }

    @Test
    void settingTheRoleAUserAlreadyHasIsANoOpWithoutAuditRow() throws Exception {
        Fixture f = fixture("d2_same");

        changeProfileRole(f.owner(), f.profile().getId(), f.member().getId(), "USER").andExpect(status().isOk());

        assertEquals(ProfileRole.USER, profileRole(f.member().getId(), f.profile().getId()));
        assertEquals(0, auditRows("profile.role_changed", f.profile().getId()));
    }

    @Test
    void aProfileAdminCannotChangeProfileRoles() throws Exception {
        Fixture f = fixture("d2_admin");
        String p = f.profile().getId();
        setProfileRole(f.admin(), p, ProfileRole.ADMIN);

        changeProfileRole(f.admin(), p, f.member().getId(), "ADMIN")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1102));

        assertEquals(ProfileRole.USER, profileRole(f.member().getId(), p));
    }

    @Test
    void ownerClientSelfAndRolesOutsideAdminUserAreRejectedAndUnknownTargetsAreNotFound() throws Exception {
        Fixture f = fixture("d2_invalid");
        String p = f.profile().getId();
        User coOwner = grant(newUser("d2_coowner"), p, ProfileRole.OWNER);
        User client = grant(newUser("d2_client"), p, ProfileRole.CLIENT);
        String m = f.member().getId();

        changeProfileRole(f.owner(), p, m, "OWNER").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1343));
        changeProfileRole(f.owner(), p, m, "CLIENT").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1343));
        changeProfileRole(f.owner(), p, coOwner.getId(), "ADMIN").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1343));
        changeProfileRole(f.owner(), p, client.getId(), "ADMIN").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1343));
        changeProfileRole(f.owner(), p, f.owner().getId(), "ADMIN").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1343));
        changeProfileRole(f.owner(), p, newUser("d2_stranger").getId(), "ADMIN")
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1122));

        assertEquals(ProfileRole.USER, profileRole(m, p));
        assertEquals(ProfileRole.OWNER, profileRole(coOwner.getId(), p));
        assertEquals(ProfileRole.CLIENT, profileRole(client.getId(), p));
        assertEquals(ProfileRole.OWNER, profileRole(f.owner().getId(), p));
    }

    @Test
    void profileRoleChangeOnAForeignProfileLooksLikeARandomId() throws Exception {
        Fixture f = fixture("d2_idor");
        User intruder = newUser("d2_intruder");

        String real = changeProfileRole(intruder, f.profile().getId(), f.member().getId(), "ADMIN")
                .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString();
        String random = changeProfileRole(intruder, UUID.randomUUID().toString(), f.member().getId(), "ADMIN")
                .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString();

        assertEquals(real, random);
    }

    // =====================================================================================================
    // D3 — POST /api/v1/profiles/{profileId}/ownership-transfer
    // =====================================================================================================

    /**
     * Tái hiện AF-12. Bản chỉ đổi {@code ProfileAccess} (port nguyên hệ cũ) để chủ cũ là OWNER mọi workspace còn chủ mới không phải
     * thành viên — sau đó không ai nâng được ai lên OWNER nữa. Test đòi workspace đi theo, và chỉ những workspace chủ cũ SỞ HỮU.
     */
    @Test
    void transferringTheProfileCarriesEveryWorkspaceTheOldOwnerOwnsAndNothingElse() throws Exception {
        Fixture f = fixture("d3_ok");
        String p = f.profile().getId();
        String ws = f.workspace().getId();
        User owner = f.owner();
        User target = f.member();
        User other = grant(newUser("d3_other"), p, ProfileRole.ADMIN);
        Workspace trashed = extraWorkspace(p, WorkspaceStatus.SOFT_DELETED);
        join(owner, trashed.getId(), WorkspaceRole.OWNER);
        Workspace othersWorkspace = extraWorkspace(p, WorkspaceStatus.ACTIVE);
        join(other, othersWorkspace.getId(), WorkspaceRole.OWNER);
        Workspace coWorkspace = extraWorkspace(p, WorkspaceStatus.ACTIVE);
        join(other, coWorkspace.getId(), WorkspaceRole.OWNER);
        join(owner, coWorkspace.getId(), WorkspaceRole.ADMIN);

        transfer(owner, p, target.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profileId").value(p))
                .andExpect(jsonPath("$.data.newOwnerUserId").value(target.getId()))
                .andExpect(jsonPath("$.data.workspacesTransferred").value(2));

        assertEquals(ProfileRole.ADMIN, profileRole(owner.getId(), p));
        assertEquals(ProfileRole.OWNER, profileRole(target.getId(), p));
        assertEquals(1, profileAccessRepository.countByProfileIdAndRole(p, ProfileRole.OWNER));

        assertEquals(WorkspaceRole.OWNER, workspaceRole(target.getId(), ws), "MEMBER sẵn có ⇒ lên OWNER");
        assertEquals(WorkspaceRole.ADMIN, workspaceRole(owner.getId(), ws));
        assertEquals(3, workspaceMemberRepository.findByWorkspaceId(ws).size(), "không nhân đôi hàng");
        assertEquals(WorkspaceRole.OWNER, workspaceRole(target.getId(), trashed.getId()), "workspace trong thùng rác cũng đi theo");
        assertEquals(WorkspaceRole.ADMIN, workspaceRole(owner.getId(), trashed.getId()));
        assertNull(workspaceRole(target.getId(), othersWorkspace.getId()), "workspace của OWNER khác không đụng");
        assertEquals(WorkspaceRole.OWNER, workspaceRole(other.getId(), othersWorkspace.getId()));
        assertNull(workspaceRole(target.getId(), coWorkspace.getId()), "chủ cũ chỉ là ADMIN ở đây ⇒ không có gì để chuyển");
        assertEquals(WorkspaceRole.ADMIN, workspaceRole(owner.getId(), coWorkspace.getId()));

        // Hệ quả AF-12: chủ cũ hết cấp được OWNER, chủ mới cấp được — và khôi phục được workspace trong thùng rác.
        changeWorkspaceRole(owner, ws, f.admin().getId(), "OWNER")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));
        changeWorkspaceRole(target, ws, f.admin().getId(), "OWNER").andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/workspaces/" + trashed.getId() + "/restore")
                        .with(csrf())
                        .header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());

        assertEquals(1, auditRows("profile.ownership_transferred", p));
    }

    @Test
    void theNewOwnerReceivesWorkspacesEvenWhenAlreadyOwningTheTenWorkspaceCap() throws Exception {
        Fixture f = fixture("d3_cap");
        String p = f.profile().getId();
        for (int i = 0; i < 10; i++) {
            join(f.member(), extraWorkspace(p, WorkspaceStatus.ACTIVE).getId(), WorkspaceRole.OWNER);
        }

        transfer(f.owner(), p, f.member().getId()).andExpect(status().isOk());

        assertEquals(11, workspaceMemberRepository.countByUserIdAndRoleInProfileWithWorkspaceStatus(
                f.member().getId(), WorkspaceRole.OWNER, p, WorkspaceStatus.ACTIVE), "trần 10 là trần của đường TẠO (D-AF-12)");
    }

    @Test
    void invalidTransfersAreRejectedAndLeaveOwnershipWhereItWas() throws Exception {
        Fixture f = fixture("d3_invalid");
        String p = f.profile().getId();
        User coOwner = grant(newUser("d3_coowner"), p, ProfileRole.OWNER);
        User client = grant(newUser("d3_client"), p, ProfileRole.CLIENT);

        transfer(f.owner(), p, f.owner().getId()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1343));
        transfer(f.owner(), p, coOwner.getId()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1343));
        transfer(f.owner(), p, client.getId()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1343));
        transfer(f.owner(), p, newUser("d3_stranger").getId()).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1122));
        setProfileRole(f.admin(), p, ProfileRole.ADMIN);
        transfer(f.admin(), p, f.member().getId()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));

        assertEquals(ProfileRole.OWNER, profileRole(f.owner().getId(), p));
        assertEquals(ProfileRole.USER, profileRole(f.member().getId(), p));
        assertEquals(WorkspaceRole.OWNER, workspaceRole(f.owner().getId(), f.workspace().getId()));
        assertEquals(0, auditRows("profile.ownership_transferred", p));
    }

    @Test
    void ownershipTransferOnAForeignProfileLooksLikeARandomId() throws Exception {
        Fixture f = fixture("d3_idor");
        User intruder = newUser("d3_intruder");

        String real = transfer(intruder, f.profile().getId(), intruder.getId())
                .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString();
        String random = transfer(intruder, UUID.randomUUID().toString(), intruder.getId())
                .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString();

        assertEquals(real, random);
    }

    /**
     * O→A và O→B cùng lúc. Kẻ thua hoặc đọc thấy mình đã hết OWNER (1102), hoặc chờ khoá hàng rồi CAS đếm 0 (1344) — không bao giờ
     * cả hai cùng thắng (profile hai OWNER, workspace hai OWNER).
     */
    @Test
    void twoConcurrentTransfersFromTheSameOwnerLeaveExactlyOneOwner() throws Exception {
        Fixture f = fixture("d3_race");
        String p = f.profile().getId();
        String ws = f.workspace().getId();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch startingGate = new CountDownLatch(1);
        try {
            Future<Integer> toAdmin = pool.submit(() -> {
                startingGate.await();
                return transfer(f.owner(), p, f.admin().getId()).andReturn().getResponse().getStatus();
            });
            Future<Integer> toMember = pool.submit(() -> {
                startingGate.await();
                return transfer(f.owner(), p, f.member().getId()).andReturn().getResponse().getStatus();
            });
            startingGate.countDown();
            List<Integer> statuses = List.of(toAdmin.get(30, TimeUnit.SECONDS), toMember.get(30, TimeUnit.SECONDS));

            assertEquals(1, statuses.stream().filter(s -> s == 200).count(), "đúng một lượt thắng: " + statuses);
            assertTrue(statuses.stream().allMatch(s -> s == 200 || s == 403 || s == 409), "kẻ thua là 1102 hoặc 1344: " + statuses);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, profileAccessRepository.countByProfileIdAndRole(p, ProfileRole.OWNER));
        assertEquals(ProfileRole.ADMIN, profileRole(f.owner().getId(), p));
        assertEquals(1, workspaceMemberRepository.countByWorkspaceIdAndRole(ws, WorkspaceRole.OWNER));
        assertEquals(WorkspaceRole.ADMIN, workspaceRole(f.owner().getId(), ws));
    }

    // =====================================================================================================
    // D4 — chuyển riêng một workspace = changeMemberRole hai bước (hành vi ĐÃ CÓ, không endpoint mới)
    // =====================================================================================================

    @Test
    void aSingleWorkspaceIsHandedOverWithChangeMemberRoleInTwoStepsNeverLeavingItOwnerless() throws Exception {
        Fixture f = fixture("d4");
        String ws = f.workspace().getId();

        changeWorkspaceRole(f.owner(), ws, f.owner().getId(), "ADMIN")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1116));
        changeWorkspaceRole(f.admin(), ws, f.member().getId(), "OWNER")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1102));

        changeWorkspaceRole(f.owner(), ws, f.member().getId(), "OWNER").andExpect(status().isOk());
        changeWorkspaceRole(f.owner(), ws, f.owner().getId(), "ADMIN").andExpect(status().isOk());

        assertEquals(WorkspaceRole.OWNER, workspaceRole(f.member().getId(), ws));
        assertEquals(WorkspaceRole.ADMIN, workspaceRole(f.owner().getId(), ws));
        assertEquals(1, workspaceMemberRepository.countByWorkspaceIdAndRole(ws, WorkspaceRole.OWNER));
    }

    // =====================================================================================================
    // D5 — E4 DELETE /api/v1/profiles/{profileId}/cross-team-access/{userId}
    // =====================================================================================================

    /**
     * Unique V1 {@code (workspaceId, invitedUserId, status)} phủ MỌI status: hàng ACCEPTED của lần vào trước còn nằm đó thì lượt accept
     * sau (bị gỡ khỏi profile, được mời lại) va unique ngay ở CAS PENDING→ACCEPTED. OC D1 (V50) thu unique về partial PENDING nên
     * va này không còn dù E4 có xoá hay không; test giữ lại để ghim đường "gỡ → mời lại → accept" vẫn thông.
     */
    @Test
    void aUserRemovedFromTheProfileCanBeInvitedAgainAndAccept() {
        Fixture f = fixture("d5_reinvite");
        String p = f.profile().getId();
        String ws = f.workspace().getId();
        User guest = newUser("d5_guest");

        String first = invite(f.owner(), ws, guest).getInvitationId();
        workspaceInvitationService.acceptInvitation(guest.getId(), first);
        assertEquals(ProfileRole.USER, profileRole(guest.getId(), p));

        crossTeamAccessService.removeCrossTeamAccess(f.owner().getId(), p, guest.getId());
        assertNull(profileRole(guest.getId(), p));
        assertNull(workspaceRole(guest.getId(), ws));

        String second = invite(f.owner(), ws, guest).getInvitationId();
        assertDoesNotThrow(() -> workspaceInvitationService.acceptInvitation(guest.getId(), second),
                "hàng ACCEPTED cũ phải bị E4 xoá — không thì accept lần hai va unique (workspaceId, invitedUserId, status)");
        assertEquals(WorkspaceRole.MEMBER, workspaceRole(guest.getId(), ws));
    }

    @Test
    void removalDeletesTheUsersInvitationsAndAccessRequestsInThatProfileOnly() {
        Fixture f = fixture("d5_cleanup");
        Fixture elsewhere = fixture("d5_elsewhere");
        String p = f.profile().getId();
        User guest = grant(newUser("d5_cleanup_guest"), p, ProfileRole.USER);
        join(guest, f.workspace().getId(), WorkspaceRole.MEMBER);
        Workspace active = extraWorkspace(p, WorkspaceStatus.ACTIVE);
        Workspace trashed = extraWorkspace(p, WorkspaceStatus.SOFT_DELETED);
        invitationRow(f.workspace().getId(), guest, f.owner(), InvitationStatus.ACCEPTED);
        invitationRow(active.getId(), guest, f.owner(), InvitationStatus.PENDING);
        invitationRow(trashed.getId(), guest, f.owner(), InvitationStatus.DECLINED);
        WorkspaceInvitation kept = invitationRow(elsewhere.workspace().getId(), guest, elsewhere.owner(), InvitationStatus.PENDING);
        accessRequest(guest, p, f.owner(), AccessRequestStatus.APPROVED);
        accessRequest(guest, elsewhere.profile().getId(), elsewhere.owner(), AccessRequestStatus.PENDING);

        crossTeamAccessService.removeCrossTeamAccess(f.owner().getId(), p, guest.getId());

        List<String> left = workspaceInvitationRepository.findAll().stream()
                .filter(i -> guest.getId().equals(i.getInvitedUserId()))
                .map(WorkspaceInvitation::getId)
                .toList();
        assertEquals(List.of(kept.getId()), left, "chỉ lời mời ở profile khác được giữ — mọi status, mọi workspace (kể cả thùng rác) của profile này đi hết");
        assertTrue(profileAccessRequestRepository.findByUserIdAndTargetProfileId(guest.getId(), p).isEmpty());
        assertTrue(profileAccessRequestRepository.findByUserIdAndTargetProfileId(guest.getId(), elsewhere.profile().getId()).isPresent());
    }

    /**
     * D-AF-16, tái hiện TẤT ĐỊNH. Một kết nối JDBC giữ khoá hàng {@code ProfileAccess} của người bị gỡ, nên E4 đọc thấy USER, qua mọi
     * guard rồi đứng chờ ở lệnh xoá. Trong lúc đó chính kết nối ấy làm việc của một D3 (người bị gỡ ⇒ OWNER, chủ cũ ⇒ ADMIN) rồi
     * commit. Xoá theo id thì xoá luôn OWNER vừa lên ⇒ profile 0 OWNER; xoá có điều kiện "role vẫn là USER đã đọc" được Postgres đánh
     * giá lại sau khoá và đếm 0 ⇒ 1344.
     */
    @Test
    void removalRacingAnOwnershipTransferNeverLeavesTheProfileWithoutAnOwner() throws Exception {
        Fixture f = fixture("d5_race");
        String p = f.profile().getId();
        String target = f.member().getId();

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection lock = dataSource.getConnection()) {
            lock.setAutoCommit(false);
            try (PreparedStatement s = lock.prepareStatement(
                    "SELECT 1 FROM \"ProfileAccess\" WHERE \"userId\" = ? AND \"profileId\" = ? FOR UPDATE")) {
                s.setString(1, target);
                s.setString(2, p);
                s.executeQuery().close();
            }

            Future<?> removal = pool.submit(() -> crossTeamAccessService.removeCrossTeamAccess(f.owner().getId(), p, target));
            awaitALockWaiter(lock);

            setRoleOverJdbc(lock, target, p, "OWNER");
            setRoleOverJdbc(lock, f.owner().getId(), p, "ADMIN");
            lock.commit();

            ExecutionException e = assertThrows(ExecutionException.class, () -> removal.get(20, TimeUnit.SECONDS),
                    "E4 không được xoá một người vừa thành OWNER");
            assertTrue(e.getCause() instanceof AppException ae && ae.getErrorCode() == ErrorCode.PROFILE_MEMBERSHIP_CONFLICT,
                    "phải là 1344, nhận: " + e.getCause());
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, profileAccessRepository.countByProfileIdAndRole(p, ProfileRole.OWNER));
        assertEquals(ProfileRole.OWNER, profileRole(target, p));
    }

    // =====================================================================================================
    // OC D2 (OPEN_ITEMS N55, Q-OC-14 = a) — "OWNER cuối" đếm dưới pg_advisory_xact_lock
    // =====================================================================================================

    /**
     * N55, tái hiện TẤT ĐỊNH ở cấp Profile. Một kết nối JDBC đóng vai lượt gỡ THỨ NHẤT (B gỡ A): nó đã vào guard — cầm
     * {@code pg_advisory_xact_lock} đúng key của guard — và đã xoá hàng của A nhưng chưa commit. Lượt THỨ HAI (A gỡ B) đi qua service
     * thật. Trước D2 nó đếm thấy 2 OWNER (hàng A chưa commit vẫn hiện dưới Read Committed), qua guard, xoá B, commit ⇒ profile
     * 0 OWNER. Sau D2 nó đứng ở advisory lock, đếm lại sau khi lượt đầu commit ⇒ còn 1 ⇒ 1123, B vẫn là OWNER.
     */
    @Test
    void twoOwnersRemovingEachOtherFromTheProfileNeverLeaveItWithoutAnOwner() throws Exception {
        Fixture f = fixture("d2_profile_race");
        String p = f.profile().getId();
        User a = f.owner();
        User b = grant(newUser("d2_owner_b"), p, ProfileRole.OWNER);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection firstRemoval = dataSource.getConnection()) {
            firstRemoval.setAutoCommit(false);
            acquireAdvisoryLockOverJdbc(firstRemoval, ProfileMemberGuard.ownersLockKey(p));
            deleteRowOverJdbc(firstRemoval, "DELETE FROM \"ProfileAccess\" WHERE \"userId\" = ? AND \"profileId\" = ?", a.getId(), p);

            Future<?> secondRemoval = pool.submit(() -> crossTeamAccessService.removeCrossTeamAccess(a.getId(), p, b.getId()));
            awaitBlockedOnALockOrFinished(firstRemoval, secondRemoval);
            firstRemoval.commit();

            ExecutionException e = assertThrows(ExecutionException.class, () -> secondRemoval.get(20, TimeUnit.SECONDS),
                    "lượt gỡ thứ hai phải đếm lại SAU khi lượt đầu commit — không được gỡ OWNER cuối của profile");
            assertTrue(e.getCause() instanceof AppException ae && ae.getErrorCode() == ErrorCode.PROFILE_LAST_OWNER,
                    "phải là 1123, nhận: " + e.getCause());
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, profileAccessRepository.countByProfileIdAndRole(p, ProfileRole.OWNER));
        assertEquals(ProfileRole.OWNER, profileRole(b.getId(), p));
    }

    /** N55 ở cấp Workspace, cùng khuôn: hai OWNER của workspace gỡ nhau qua {@code removeMember}. */
    @Test
    void twoOwnersRemovingEachOtherFromTheWorkspaceNeverLeaveItWithoutAnOwner() throws Exception {
        Fixture f = fixture("d2_ws_race");
        String ws = f.workspace().getId();
        User a = f.owner();
        User b = grant(newUser("d2_ws_owner_b"), f.profile().getId(), ProfileRole.USER);
        join(b, ws, WorkspaceRole.OWNER);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection firstRemoval = dataSource.getConnection()) {
            firstRemoval.setAutoCommit(false);
            acquireAdvisoryLockOverJdbc(firstRemoval, WorkspaceMemberGuard.ownersLockKey(ws));
            deleteRowOverJdbc(firstRemoval, "DELETE FROM \"WorkspaceMember\" WHERE \"userId\" = ? AND \"workspaceId\" = ?", a.getId(), ws);

            Future<?> secondRemoval = pool.submit(() -> workspaceService.removeMember(a.getId(), ws, b.getId()));
            awaitBlockedOnALockOrFinished(firstRemoval, secondRemoval);
            firstRemoval.commit();

            ExecutionException e = assertThrows(ExecutionException.class, () -> secondRemoval.get(20, TimeUnit.SECONDS),
                    "lượt gỡ thứ hai phải đếm lại SAU khi lượt đầu commit — không được gỡ OWNER cuối của workspace");
            assertTrue(e.getCause() instanceof AppException ae && ae.getErrorCode() == ErrorCode.WORKSPACE_LAST_OWNER,
                    "phải là 1116, nhận: " + e.getCause());
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, workspaceMemberRepository.countByWorkspaceIdAndRole(ws, WorkspaceRole.OWNER));
        assertEquals(WorkspaceRole.OWNER, workspaceRole(b.getId(), ws));
    }

    // =====================================================================================================
    // fixtures
    // =====================================================================================================

    /** owner = Profile OWNER + Workspace OWNER · admin = Profile USER + Workspace ADMIN · member = Profile USER + Workspace MEMBER. */
    private record Fixture(User owner, User admin, User member, Profile profile, Workspace workspace) {
    }

    private Fixture fixture(String tag) {
        User owner = newUser(tag + "_owner");
        User admin = newUser(tag + "_admin");
        User member = newUser(tag + "_member");
        Profile profile = profileRepository.save(Profile.builder().name("AFD_" + tag + "_" + UUID.randomUUID()).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(member.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());
        Workspace ws = workspaceRepository.saveAndFlush(Workspace.builder().name("WS_" + tag + "_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).cycleMonth(8).cycleYear(2026).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(member.getId()).workspaceId(ws.getId()).role(WorkspaceRole.MEMBER).build());
        return new Fixture(owner, admin, member, profile, ws);
    }

    private User newUser(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com").role(UserRole.USER).sessionVersion(0).build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private org.springframework.test.web.servlet.ResultActions rename(User caller, String workspaceId, String name) throws Exception {
        return mockMvc.perform(patch("/api/v1/workspaces/" + workspaceId)
                .with(csrf())
                .header("Authorization", bearerFor(caller))
                .contentType("application/json")
                .content("{\"name\":\"" + name + "\"}"));
    }

    private long auditRows(String action, String targetId) {
        return auditLogRepository.findAll().stream()
                .filter(r -> action.equals(r.getAction()) && targetId.equals(r.getTargetId()))
                .count();
    }

    private org.springframework.test.web.servlet.ResultActions changeProfileRole(User caller, String profileId, String targetUserId,
                                                                                String role) throws Exception {
        return mockMvc.perform(patch("/api/v1/profiles/" + profileId + "/members/" + targetUserId + "/role")
                .with(csrf())
                .header("Authorization", bearerFor(caller))
                .contentType("application/json")
                .content("{\"role\":\"" + role + "\"}"));
    }

    private org.springframework.test.web.servlet.ResultActions transfer(User caller, String profileId, String targetUserId) throws Exception {
        return mockMvc.perform(post("/api/v1/profiles/" + profileId + "/ownership-transfer")
                .with(csrf())
                .header("Authorization", bearerFor(caller))
                .contentType("application/json")
                .content("{\"targetUserId\":\"" + targetUserId + "\"}"));
    }

    private org.springframework.test.web.servlet.ResultActions changeWorkspaceRole(User caller, String workspaceId, String targetUserId,
                                                                                  String role) throws Exception {
        return mockMvc.perform(patch("/api/v1/workspaces/" + workspaceId + "/members/" + targetUserId + "/role")
                .with(csrf())
                .header("Authorization", bearerFor(caller))
                .contentType("application/json")
                .content("{\"role\":\"" + role + "\"}"));
    }

    private ProfileRole profileRole(String userId, String profileId) {
        return profileAccessRepository.findByUserIdAndProfileId(userId, profileId).map(ProfileAccess::getRole).orElse(null);
    }

    private WorkspaceRole workspaceRole(String userId, String workspaceId) {
        return workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, workspaceId).map(WorkspaceMember::getRole).orElse(null);
    }

    private User grant(User user, String profileId, ProfileRole role) {
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profileId).role(role).build());
        return user;
    }

    private void setProfileRole(User user, String profileId, ProfileRole role) {
        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(user.getId(), profileId).orElseThrow();
        access.setRole(role);
        profileAccessRepository.saveAndFlush(access);
    }

    private void join(User user, String workspaceId, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(workspaceId).role(role).build());
    }

    private Workspace extraWorkspace(String profileId, WorkspaceStatus status) {
        Workspace.WorkspaceBuilder builder = Workspace.builder().name("WSX_" + UUID.randomUUID()).profileId(profileId).status(status);
        if (status == WorkspaceStatus.SOFT_DELETED) {
            builder.deletedAt(LocalDateTime.now().minusDays(1)).hardDeleteAfter(LocalDateTime.now().plusDays(29));
        }
        return workspaceRepository.saveAndFlush(builder.build());
    }

    private static BillingProfileRequest billingRequest() {
        return BillingProfileRequest.builder().profileName("Studio " + UUID.randomUUID()).beneficiaryName("B").bankName("K")
                .accountNumber("1").build();
    }

    private InviteToWorkspaceResponse invite(User caller, String workspaceId, User invitee) {
        return workspaceInvitationService.inviteToWorkspace(caller.getId(), workspaceId,
                InviteToWorkspaceRequest.builder().usernameOrEmail(invitee.getEmail()).role(WorkspaceRole.MEMBER).build());
    }

    private WorkspaceInvitation invitationRow(String workspaceId, User invitee, User inviter, InvitationStatus status) {
        return workspaceInvitationRepository.saveAndFlush(WorkspaceInvitation.builder()
                .workspaceId(workspaceId).invitedUserId(invitee.getId()).invitedById(inviter.getId()).role(WorkspaceRole.MEMBER)
                .token(UUID.randomUUID().toString()).status(status).expiresAt(LocalDateTime.now().plusDays(1)).build());
    }

    private void accessRequest(User user, String profileId, User requestedBy, AccessRequestStatus status) {
        profileAccessRequestRepository.saveAndFlush(ProfileAccessRequest.builder()
                .userId(user.getId()).targetProfileId(profileId).requestedById(requestedBy.getId()).status(status).build());
    }

    /** Chờ tới khi có một phiên Postgres đang đợi khoá (E4 đứng ở lệnh xoá) — không đoán bằng sleep cố định. */
    private static void awaitALockWaiter(Connection connection) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            try (PreparedStatement s = connection.prepareStatement(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'");
                 ResultSet rs = s.executeQuery()) {
                if (rs.next() && rs.getLong(1) > 0) {
                    return;
                }
            }
            Thread.sleep(50);
        }
        fail("E4 không đứng chờ khoá hàng ProfileAccess trong 15 giây");
    }

    /** OC D2: cùng key với guard ⇒ cùng khoá — {@code hashtext} là namespace chung, key phải giống từng ký tự. */
    private static void acquireAdvisoryLockOverJdbc(Connection connection, String key) throws Exception {
        try (PreparedStatement s = connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtext(?))")) {
            s.setString(1, key);
            s.executeQuery().close();
        }
    }

    private static void deleteRowOverJdbc(Connection connection, String sql, String first, String second) throws Exception {
        try (PreparedStatement s = connection.prepareStatement(sql)) {
            s.setString(1, first);
            s.setString(2, second);
            assertEquals(1, s.executeUpdate());
        }
    }

    /**
     * OC D2: chờ lượt thứ hai HOẶC đứng ở khoá (sau D2) HOẶC chạy xong luôn (trước D2) — để lượt đỏ rơi đúng vào assert
     * "phải bị chặn" thay vì hết giờ chờ một waiter không bao giờ tới.
     */
    private static void awaitBlockedOnALockOrFinished(Connection connection, Future<?> other) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            if (other.isDone()) {
                return;
            }
            try (PreparedStatement s = connection.prepareStatement(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'");
                 ResultSet rs = s.executeQuery()) {
                if (rs.next() && rs.getLong(1) > 0) {
                    return;
                }
            }
            Thread.sleep(50);
        }
        fail("lượt gỡ thứ hai không đứng chờ khoá cũng không chạy xong trong 15 giây");
    }

    private static void setRoleOverJdbc(Connection connection, String userId, String profileId, String role) throws Exception {
        try (PreparedStatement s = connection.prepareStatement(
                "UPDATE \"ProfileAccess\" SET role = CAST(? AS \"ProfileRole\") WHERE \"userId\" = ? AND \"profileId\" = ?")) {
            s.setString(1, role);
            s.setString(2, userId);
            s.setString(3, profileId);
            assertEquals(1, s.executeUpdate());
        }
    }
}
