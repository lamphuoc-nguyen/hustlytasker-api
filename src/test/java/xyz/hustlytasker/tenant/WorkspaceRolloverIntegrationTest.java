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
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
public class WorkspaceRolloverIntegrationTest {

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
    private WorkspaceSettingsRepository workspaceSettingsRepository;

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

    private Workspace newSourceWorkspace(String name, String profileId, User creator, WorkspaceRole role) {
        // Rollover now trusts cycleMonth/cycleYear (structured columns), not the display name — mirror what
        // D1's create-workspace path does at insert time: best-effort parse "Tháng M/YYYY" into those columns.
        var cycle = xyz.hustlytasker.tenant.util.WorkspaceCycleParser.parse(name).orElse(null);
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name(name).profileId(profileId).status(WorkspaceStatus.ACTIVE)
                .cycleMonth(cycle == null ? null : cycle.month())
                .cycleYear(cycle == null ? null : cycle.year())
                .build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(creator.getId()).workspaceId(ws.getId()).role(role).build());
        return ws;
    }

    // E1 + E2 + E7: ADMIN triggers rollover -> next-month Workspace created, tasksCopied=0 (F04 stub). AF B3: the caller keeps its
    // source role (ADMIN) on the new workspace — no longer granted OWNER; see rollover_byAWorkspaceAdmin_copiesEverySourceOwner….
    @Test
    void rollover_asAdmin_createsNextMonthWorkspace() throws Exception {
        User admin = newUser("e_ok_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("EProfile").build());
        Workspace source = newSourceWorkspace("Tháng 1/2026", profile.getId(), admin, WorkspaceRole.ADMIN);

        mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.newWorkspaceName").value("Tháng 2/2026"))
                .andExpect(jsonPath("$.data.tasksCopied").value(0));
    }

    // E2 fix: chained rollover (rollover the workspace that rollover itself just created) proves the
    // structured cycleMonth/cycleYear columns — not a name re-parse — drive the next cycle correctly.
    @Test
    void rollover_chained_usesStructuredCycleColumnsNotNameReparse() throws Exception {
        User admin = newUser("e_chain_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("EChainProfile").build());
        Workspace source = newSourceWorkspace("Tháng 1/2026", profile.getId(), admin, WorkspaceRole.ADMIN);

        var first = mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.newWorkspaceName").value("Tháng 2/2026"))
                .andReturn();
        String secondWorkspaceId = first.getResponse().getContentAsString().split("\"newWorkspaceId\":\"")[1].split("\"")[0];
        // AF B3: rollover carried admin over as ADMIN (its source role) — still enough to roll the second workspace over.

        mockMvc.perform(post("/api/v1/workspaces/" + secondWorkspaceId + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.newWorkspaceName").value("Tháng 3/2026"));
    }

    // E2: December source rolls into January of the following year.
    @Test
    void rollover_decemberSource_rollsIntoNextYear() throws Exception {
        User owner = newUser("e_dec_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("EDecProfile").build());
        Workspace source = newSourceWorkspace("Tháng 12/2026", profile.getId(), owner, WorkspaceRole.OWNER);

        mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.newWorkspaceName").value("Tháng 1/2027"));
    }

    // E2: source name not matching "Tháng M/YYYY" -> never got cycleMonth/cycleYear populated -> rejected clearly.
    @Test
    void rollover_invalidSourceName_isRejected() throws Exception {
        User admin = newUser("e_badname_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("EBadNameProfile").build());
        Workspace source = newSourceWorkspace("Random Workspace", profile.getId(), admin, WorkspaceRole.ADMIN);

        mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1106));
    }

    // E3: target month name already exists as an ACTIVE workspace in the same Profile -> clear business error.
    @Test
    void rollover_duplicateTargetName_isRejected() throws Exception {
        User admin = newUser("e_dup_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("EDupProfile").build());
        Workspace source = newSourceWorkspace("Tháng 1/2026", profile.getId(), admin, WorkspaceRole.ADMIN);
        workspaceRepository.save(Workspace.builder().name("Tháng 2/2026").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());

        mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1107));
    }

    // E4: user already OWNER of 10 ACTIVE workspaces in this Profile -> limit error, no 11th created.
    @Test
    void rollover_limitReached_isRejected() throws Exception {
        User owner = newUser("e_limit_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("ELimitProfile").build());
        Workspace source = newSourceWorkspace("Tháng 1/2026", profile.getId(), owner, WorkspaceRole.OWNER);
        for (int i = 0; i < 9; i++) {
            Workspace extra = workspaceRepository.save(Workspace.builder().name("Extra " + i).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
            workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(extra.getId()).role(WorkspaceRole.OWNER).build());
        }
        // owner now owns 10 ACTIVE workspaces total in this Profile (source + 9 extras).

        mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1108));
    }

    // AF B3 (OPEN_ITEMS N46 (4), D-AF-5): trước bản vá, ADMIN rollover ra workspace tháng sau với CHÍNH MÌNH là OWNER duy nhất —
    // OWNER cũ không được chép sang, tức một đường chiếm quyền sở hữu vòng qua yêu cầu Profile ADMIN của createWorkspace. Nay mọi
    // OWNER nguồn được chép, người gọi giữ đúng role nguồn của mình.
    @Test
    void rollover_byAWorkspaceAdmin_copiesEverySourceOwnerAndKeepsTheCallerAsAdmin() throws Exception {
        User owner1 = newUser("b3_owner1_" + UUID.randomUUID());
        User owner2 = newUser("b3_owner2_" + UUID.randomUUID());
        User admin = newUser("b3_admin_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("B3Profile").build());
        Workspace source = newSourceWorkspace("Tháng 3/2026", profile.getId(), owner1, WorkspaceRole.OWNER);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner2.getId()).workspaceId(source.getId()).role(WorkspaceRole.OWNER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(source.getId()).role(WorkspaceRole.ADMIN).build());

        var result = mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andReturn();
        String newWorkspaceId = result.getResponse().getContentAsString().split("\"newWorkspaceId\":\"")[1].split("\"")[0];

        java.util.Map<String, WorkspaceRole> roles = workspaceMemberRepository.findByWorkspaceId(newWorkspaceId).stream()
                .collect(java.util.stream.Collectors.toMap(WorkspaceMember::getUserId, WorkspaceMember::getRole));
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Map.of(
                owner1.getId(), WorkspaceRole.OWNER,
                owner2.getId(), WorkspaceRole.OWNER,
                admin.getId(), WorkspaceRole.ADMIN), roles);
    }

    // AF B3 (D-AF-5): trần 10 workspace sở hữu kiểm cho TỪNG OWNER được chép, không chỉ người gọi — chép một OWNER đã chạm trần là
    // lách đúng luật F02-3.
    @Test
    void rollover_isRejectedWhenACopiedOwnerIsAlreadyAtTheOwnershipLimit() throws Exception {
        User owner = newUser("b3_limit_owner_" + UUID.randomUUID());
        User admin = newUser("b3_limit_admin_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("B3LimitProfile").build());
        Workspace source = newSourceWorkspace("Tháng 1/2026", profile.getId(), owner, WorkspaceRole.OWNER);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(source.getId()).role(WorkspaceRole.ADMIN).build());
        for (int i = 0; i < 9; i++) {
            Workspace extra = workspaceRepository.save(Workspace.builder().name("Extra " + i).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
            workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(extra.getId()).role(WorkspaceRole.OWNER).build());
        }

        mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1108));

        org.junit.jupiter.api.Assertions.assertTrue(workspaceRepository.findByProfileIdAndStatus(profile.getId(), WorkspaceStatus.ACTIVE)
                .stream().noneMatch(w -> w.getName().equals("Tháng 2/2026")));
    }

    // Spec 7.1 / AC50: September has T1 and T3 on (plus non-default team permissions, C3, T4, T5) → October starts with all
    // of them. T2 restarts counting at the copy, so September's comments never reopen an October task.
    @Test
    void rollover_copiesTheAgencySettingsToTheNewMonth() throws Exception {
        User admin = newUser("ac50_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("AC50Profile").build());
        Workspace source = newSourceWorkspace("Tháng 9/2026", profile.getId(), admin, WorkspaceRole.OWNER);
        java.time.LocalDateTime septemberStart = java.time.LocalDateTime.of(2026, 9, 1, 0, 0);
        workspaceSettingsRepository.save(WorkspaceSettings.builder().workspaceId(source.getId())
                .advanceParentOnOutputsApproved(true).autoSubmitRevisedVersions(true)
                .reopenAfterClientFeedback(true).reopenAfterClientFeedbackSince(septemberStart)
                .extendedEditorPermissions(true).supervisorReviewEveryRound(false)
                .clientDownloadPolicy(ClientDownloadPolicy.MANUAL)
                .markOverdueAndRemind(false).lockStatusForEditors(true)
                .remindWhenIdle(true).idleClientEnabled(false).idleManagerReviewDays(4)
                .build());

        var result = mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andReturn();
        String newWorkspaceId = result.getResponse().getContentAsString().split("\"newWorkspaceId\":\"")[1].split("\"")[0];

        WorkspaceSettings october = workspaceSettingsRepository.findById(newWorkspaceId).orElseThrow();
        org.junit.jupiter.api.Assertions.assertTrue(october.isAdvanceParentOnOutputsApproved());
        org.junit.jupiter.api.Assertions.assertTrue(october.isAutoSubmitRevisedVersions());
        org.junit.jupiter.api.Assertions.assertTrue(october.isReopenAfterClientFeedback());
        org.junit.jupiter.api.Assertions.assertTrue(october.getReopenAfterClientFeedbackSince().isAfter(septemberStart));
        org.junit.jupiter.api.Assertions.assertTrue(october.isExtendedEditorPermissions());
        org.junit.jupiter.api.Assertions.assertFalse(october.isSupervisorReviewEveryRound());
        org.junit.jupiter.api.Assertions.assertEquals(ClientDownloadPolicy.MANUAL, october.getClientDownloadPolicy());
        org.junit.jupiter.api.Assertions.assertTrue(october.isMoveToReviewWhenReady());
        org.junit.jupiter.api.Assertions.assertFalse(october.isMarkOverdueAndRemind());
        org.junit.jupiter.api.Assertions.assertTrue(october.isLockStatusForEditors());
        org.junit.jupiter.api.Assertions.assertTrue(october.isRemindWhenIdle());
        org.junit.jupiter.api.Assertions.assertFalse(october.isIdleClientEnabled());
        org.junit.jupiter.api.Assertions.assertEquals(4, october.getIdleManagerReviewDays());
        org.junit.jupiter.api.Assertions.assertEquals(admin.getId(), october.getUpdatedById());
        // The source month keeps its own row untouched.
        org.junit.jupiter.api.Assertions.assertEquals(septemberStart,
                workspaceSettingsRepository.findById(source.getId()).orElseThrow().getReopenAfterClientFeedbackSince());
    }

    // A source that never saved its settings runs on the defaults; so does the new month (no row is invented).
    @Test
    void rollover_ofAWorkspaceOnTheDefaults_leavesTheNewMonthOnTheDefaults() throws Exception {
        User admin = newUser("ac50_def_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("AC50DefProfile").build());
        Workspace source = newSourceWorkspace("Tháng 9/2026", profile.getId(), admin, WorkspaceRole.OWNER);

        var result = mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(admin)))
                .andExpect(status().isOk())
                .andReturn();
        String newWorkspaceId = result.getResponse().getContentAsString().split("\"newWorkspaceId\":\"")[1].split("\"")[0];

        org.junit.jupiter.api.Assertions.assertTrue(workspaceSettingsRepository.findById(newWorkspaceId).isEmpty());
    }

    // F02-2: verifyAccess chỉ query WorkspaceMember (vẫn tồn tại nguyên vẹn sau soft-delete) và
    // không bao giờ load Workspace — nên trước khi vá, rollover chạy được từ chính thùng rác: sinh
    // workspace ACTIVE mới từ một nguồn đã bị xoá. Đây là call site duy nhất của verifyAccess TẠO
    // dữ liệu mới, nên là chỗ duy nhất trong bảng gap cần vá.
    @Test
    void rollover_sourceInTrash_isRejected() throws Exception {
        User owner = newUser("f022_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("F022Profile").build());
        Workspace source = newSourceWorkspace("Tháng 7/2026", profile.getId(), owner, WorkspaceRole.OWNER);

        source.setStatus(WorkspaceStatus.SOFT_DELETED);
        source.setDeletedAt(java.time.LocalDateTime.now());
        source.setHardDeleteAfter(java.time.LocalDateTime.now().plusDays(30));
        workspaceRepository.save(source);

        mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1109));

        org.junit.jupiter.api.Assertions.assertTrue(
                workspaceRepository.findByProfileIdAndStatus(profile.getId(), WorkspaceStatus.ACTIVE).isEmpty());
    }

    // E1 + D6: MEMBER role is below the required ADMIN minimum -> generic 403.
    @Test
    void rollover_asMember_returnsForbidden() throws Exception {
        User member = newUser("e_member_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("EMemberProfile").build());
        Workspace source = newSourceWorkspace("Tháng 1/2026", profile.getId(), member, WorkspaceRole.MEMBER);

        mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
    }

    // G6: real-but-foreign workspaceId vs. random UUID -> byte-identical generic response.
    @Test
    void rollover_foreignWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("e_g6_" + UUID.randomUUID());
        User owner = newUser("e_g6_owner_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("EG6Profile").build());
        Workspace source = newSourceWorkspace("Tháng 1/2026", profile.getId(), owner, WorkspaceRole.OWNER);

        var realResult = mockMvc.perform(post("/api/v1/workspaces/" + source.getId() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(post("/api/v1/workspaces/" + UUID.randomUUID() + "/rollover")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder)))
                .andExpect(status().isForbidden())
                .andReturn();

        org.junit.jupiter.api.Assertions.assertEquals(
                realResult.getResponse().getContentAsString(),
                randomResult.getResponse().getContentAsString());
    }
}
