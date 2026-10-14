package xyz.hustlytasker.tenant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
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
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Status automation v2, Agency settings → Media & workflow (spec 7.1, 7.3-7.5): V66 columns end to end, the admin log
 * (AC47), read-only for non-admins (AC49), the 1..30 day rule, T2-while-C2-off (AC34) and the shared read helper — and
 * the owner decision of 2026-10-04 (V70): every switch is off by default, with or without a settings row.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class WorkspaceSettingsIntegrationTest {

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
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired private AutomationSwitches automationSwitches;
    @Autowired private JdbcTemplate jdbc;

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private Workspace newWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("SettingsProfile").build());
        return workspaceRepository.save(Workspace.builder().name("Tháng 10/2026").profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(10).cycleYear(2026).build());
    }

    private User member(Workspace ws, WorkspaceRole role) {
        User user = newUser(role.name().toLowerCase());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private static String url(Workspace ws) {
        return "/api/v1/workspaces/" + ws.getId() + "/settings";
    }

    private List<Map<String, Object>> auditRows(Workspace ws) {
        return jdbc.queryForList("SELECT \"actorUserId\", \"beforeData\"::text AS before, \"afterData\"::text AS after "
                + "FROM \"AuditLog\" WHERE \"workspaceId\" = ? AND action = 'workspace.setting_changed' ORDER BY id", ws.getId());
    }

    // V70 (owner decision 2026-10-04): a workspace with no settings row shows — and runs with — EVERY switch off.
    @Test
    void aWorkspaceOnTheDefaultsShowsEverySwitchOffToEveryMember() throws Exception {
        Workspace ws = newWorkspace();
        User editor = member(ws, WorkspaceRole.MEMBER);

        mockMvc.perform(get(url(ws)).header("Authorization", bearer(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.moveToReviewWhenReady").value(false))
                .andExpect(jsonPath("$.data.moveOnClientChanges").value(false))
                .andExpect(jsonPath("$.data.markOverdueAndRemind").value(false))
                .andExpect(jsonPath("$.data.advanceParentOnOutputsApproved").value(false))
                .andExpect(jsonPath("$.data.reopenAfterClientFeedback").value(false))
                .andExpect(jsonPath("$.data.autoSubmitRevisedVersions").value(false))
                .andExpect(jsonPath("$.data.lockStatusForEditors").value(false))
                .andExpect(jsonPath("$.data.remindWhenIdle").value(false))
                .andExpect(jsonPath("$.data.idleManagerReviewEnabled").value(true))
                .andExpect(jsonPath("$.data.idleManagerReviewDays").value(1))
                .andExpect(jsonPath("$.data.idleEditorFixDays").value(1))
                .andExpect(jsonPath("$.data.idleClientDays").value(3))
                .andExpect(jsonPath("$.data.reopenAfterClientFeedbackEffective").value(false));
        assertTrue(workspaceSettingsRepository.findById(ws.getId()).isEmpty());
        assertEquals(AutomationSwitches.Switches.defaults(ws.getId()), automationSwitches.of(ws.getId()));
        assertAllOff(automationSwitches.of(ws.getId()));
    }

    /**
     * V70: a row created by a workspace's first save (INSERT of the workspace id only — the column defaults) has every
     * switch off except the one saved, and a bare row equals the entity defaults: the column defaults and
     * {@code WorkspaceSettings.defaults} cannot drift apart.
     */
    @Test
    void aFreshlyCreatedRowHasEverySwitchOff() throws Exception {
        Workspace ws = newWorkspace();
        User admin = member(ws, WorkspaceRole.ADMIN);

        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"lockStatusForEditors\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lockStatusForEditors").value(true))
                .andExpect(jsonPath("$.data.moveToReviewWhenReady").value(false))
                .andExpect(jsonPath("$.data.moveOnClientChanges").value(false))
                .andExpect(jsonPath("$.data.markOverdueAndRemind").value(false));
        Map<String, Object> row = jdbc.queryForMap("SELECT \"moveToReviewWhenReady\", \"moveOnClientChanges\", "
                + "\"markOverdueAndRemind\", \"advanceParentOnOutputsApproved\", \"reopenAfterClientFeedback\", "
                + "\"autoSubmitRevisedVersions\", \"remindWhenIdle\" FROM \"WorkspaceSettings\" WHERE \"workspaceId\" = ?",
                ws.getId());
        assertTrue(row.values().stream().allMatch(Boolean.FALSE::equals), row.toString());
        assertTrue(automationSwitches.t4(ws.getId()));
        assertFalse(automationSwitches.c1(ws.getId()));

        Workspace bare = newWorkspace();
        jdbc.update("INSERT INTO \"WorkspaceSettings\" (\"workspaceId\") VALUES (?)", bare.getId());
        AutomationSwitches.Switches fromColumns = automationSwitches.of(bare.getId());
        assertEquals(AutomationSwitches.Switches.defaults(bare.getId()), fromColumns);
        assertAllOff(fromColumns);
    }

    private static void assertAllOff(AutomationSwitches.Switches s) {
        assertFalse(s.c1());
        assertFalse(s.c2());
        assertFalse(s.c3());
        assertFalse(s.t1());
        assertFalse(s.t2Effective());
        assertFalse(s.reopenAfterClientFeedback());
        assertFalse(s.t3());
        assertFalse(s.t4());
        assertFalse(s.t5().enabled());
        assertTrue(s.t5().managerReviewDays().isEmpty());
        assertTrue(s.t5().editorFixDays().isEmpty());
        assertTrue(s.t5().clientDays().isEmpty());
    }

    // AC47 + AC49: three switches in one Save → all in force at once and three admin-log rows; a member reads but can't save.
    @Test
    void threeSwitchesSavedTogetherWriteThreeAdminLogRows() throws Exception {
        Workspace ws = newWorkspace();
        User admin = member(ws, WorkspaceRole.ADMIN);
        User editor = member(ws, WorkspaceRole.MEMBER);

        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"lockStatusForEditors\":true}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moveToReviewWhenReady\":true,\"lockStatusForEditors\":true,\"idleClientDays\":5,"
                                + "\"markOverdueAndRemind\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.moveToReviewWhenReady").value(true))
                .andExpect(jsonPath("$.data.lockStatusForEditors").value(true))
                .andExpect(jsonPath("$.data.idleClientDays").value(5));

        List<Map<String, Object>> rows = auditRows(ws);
        assertEquals(3, rows.size());
        assertTrue(rows.stream().allMatch(r -> admin.getId().equals(r.get("actorUserId"))));
        // C3 off was already the value (the default, V70): not a change, not a row.
        assertTrue(rows.get(0).get("before").toString().contains("\"switch\": \"C1\""), rows.toString());
        assertTrue(rows.get(0).get("before").toString().contains("\"value\": false"), rows.toString());
        assertTrue(rows.get(0).get("after").toString().contains("\"value\": true"), rows.toString());
        assertTrue(rows.get(2).get("before").toString().contains("\"value\": 3"), rows.toString());
        assertTrue(rows.get(2).get("after").toString().contains("\"value\": 5"), rows.toString());

        // The editor still reads the saved values (AC49), and the automations see them at once (AC47).
        mockMvc.perform(get(url(ws)).header("Authorization", bearer(editor)))
                .andExpect(jsonPath("$.data.lockStatusForEditors").value(true));
        assertTrue(automationSwitches.c1(ws.getId()));
        assertTrue(automationSwitches.t4(ws.getId()));

        // Saving the same values again changes nothing and logs nothing.
        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"lockStatusForEditors\":true}"))
                .andExpect(status().isOk());
        assertEquals(3, auditRows(ws).size());
    }

    @Test
    void anIdleDayCountOutside1To30IsRejected() throws Exception {
        Workspace ws = newWorkspace();
        User admin = member(ws, WorkspaceRole.OWNER);

        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"remindWhenIdle\":true,\"idleEditorFixDays\":31}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1520));

        assertTrue(workspaceSettingsRepository.findById(ws.getId()).isEmpty());
        assertTrue(auditRows(ws).isEmpty());
    }

    /**
     * Payroll round E2 (owner answer of 2026-10-14, V87) — "Count adjustments in the Monthly rank": off by default for every
     * member (with and without a settings row; the column is NOT NULL DEFAULT false), a MEMBER cannot change it (the same 403
     * and code as any other setting), an admin of another workspace cannot either, the OWNER and an ADMIN can, and each
     * change is one admin-log row named after the setting.
     */
    @Test
    void monthlyRankCountsAdjustments_offByDefault_onlyOwnerOrAdminChangeIt_strangersRefused_audited() throws Exception {
        Workspace ws = newWorkspace();
        User owner = member(ws, WorkspaceRole.OWNER);
        User admin = member(ws, WorkspaceRole.ADMIN);
        User editor = member(ws, WorkspaceRole.MEMBER);
        Workspace other = newWorkspace();
        User otherAdmin = member(other, WorkspaceRole.ADMIN);

        mockMvc.perform(get(url(ws)).header("Authorization", bearer(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.monthlyRankCountsAdjustments").value(false));

        // A member: refused exactly like a change to any other setting.
        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"lockStatusForEditors\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(editor))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"monthlyRankCountsAdjustments\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
        // An admin of another workspace: the generic 1103, for writing and for reading.
        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(otherAdmin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"monthlyRankCountsAdjustments\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
        mockMvc.perform(get(url(ws)).header("Authorization", bearer(otherAdmin)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
        assertTrue(workspaceSettingsRepository.findById(ws.getId()).isEmpty(), "nothing was written");
        assertTrue(auditRows(ws).isEmpty());

        // The OWNER switches it on; every member reads it; an ADMIN switches it off again.
        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"monthlyRankCountsAdjustments\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.monthlyRankCountsAdjustments").value(true))
                .andExpect(jsonPath("$.data.lockStatusForEditors").value(false));
        mockMvc.perform(get(url(ws)).header("Authorization", bearer(editor)))
                .andExpect(jsonPath("$.data.monthlyRankCountsAdjustments").value(true));
        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"monthlyRankCountsAdjustments\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.monthlyRankCountsAdjustments").value(false));

        List<Map<String, Object>> rows = auditRows(ws);
        assertEquals(2, rows.size(), rows.toString());
        assertEquals(owner.getId(), rows.get(0).get("actorUserId"));
        assertTrue(rows.get(0).get("after").toString().contains("\"setting\": \"monthlyRankCountsAdjustments\""), rows.toString());
        assertTrue(rows.get(0).get("before").toString().contains("\"value\": false"), rows.toString());
        assertTrue(rows.get(0).get("after").toString().contains("\"value\": true"), rows.toString());
        assertFalse(rows.get(0).get("after").toString().contains("\"switch\""), "no switch code: audited by its name");
        assertEquals(admin.getId(), rows.get(1).get("actorUserId"));
        assertTrue(rows.get(1).get("after").toString().contains("\"value\": false"), rows.toString());

        // V87: the column is NOT NULL with a false default — a bare row (another workspace's first save) reads off.
        Map<String, Object> column = jdbc.queryForMap("SELECT is_nullable, column_default FROM information_schema.columns "
                + "WHERE table_name = 'WorkspaceSettings' AND column_name = 'monthlyRankCountsAdjustments'");
        assertEquals("NO", column.get("is_nullable"));
        assertEquals("false", column.get("column_default"));
        jdbc.update("INSERT INTO \"WorkspaceSettings\" (\"workspaceId\") VALUES (?)", other.getId());
        mockMvc.perform(get(url(other)).header("Authorization", bearer(otherAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.monthlyRankCountsAdjustments").value(false));

        // V87 is IF NOT EXISTS: run again on a database that already has the column, it passes and changes nothing.
        String v87;
        try (java.io.InputStream in = getClass().getClassLoader()
                .getResourceAsStream("db/migration/V87__monthly_rank_counts_adjustments.sql")) {
            assertNotNull(in, "V87 is on the classpath");
            v87 = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        jdbc.update("UPDATE \"WorkspaceSettings\" SET \"monthlyRankCountsAdjustments\" = true WHERE \"workspaceId\" = ?",
                other.getId());
        jdbc.execute(v87);
        assertEquals(Boolean.TRUE, jdbc.queryForObject("SELECT \"monthlyRankCountsAdjustments\" FROM \"WorkspaceSettings\" "
                + "WHERE \"workspaceId\" = ?", Boolean.class, other.getId()), "a saved ON is kept");
        assertEquals(Boolean.TRUE, jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version = '87'",
                Boolean.class));
    }

    // AC34 — T2 saved on while C2 is off: stored, but not in effect.
    @Test
    void t2OnWithC2OffIsStoredButInactive() throws Exception {
        Workspace ws = newWorkspace();
        User admin = member(ws, WorkspaceRole.ADMIN);

        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moveOnClientChanges\":false,\"reopenAfterClientFeedback\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reopenAfterClientFeedback").value(true))
                .andExpect(jsonPath("$.data.reopenAfterClientFeedbackEffective").value(false));
        assertFalse(automationSwitches.t2Effective(ws.getId()));

        mockMvc.perform(patch(url(ws)).with(csrf()).header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"moveOnClientChanges\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reopenAfterClientFeedbackEffective").value(true));
        assertTrue(automationSwitches.t2Effective(ws.getId()));
        assertNotNull(automationSwitches.t2Since(ws.getId()));
    }
}
