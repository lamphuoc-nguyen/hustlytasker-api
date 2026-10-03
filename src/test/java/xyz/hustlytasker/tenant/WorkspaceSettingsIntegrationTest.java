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
 * (AC47), read-only for non-admins (AC49), the 1..30 day rule, T2-while-C2-off (AC34) and the shared read helper.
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

    @Test
    void aWorkspaceOnTheDefaultsShowsCoreOnOptionalOffToEveryMember() throws Exception {
        Workspace ws = newWorkspace();
        User editor = member(ws, WorkspaceRole.MEMBER);

        mockMvc.perform(get(url(ws)).header("Authorization", bearer(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.moveToReviewWhenReady").value(true))
                .andExpect(jsonPath("$.data.moveOnClientChanges").value(true))
                .andExpect(jsonPath("$.data.markOverdueAndRemind").value(true))
                .andExpect(jsonPath("$.data.lockStatusForEditors").value(false))
                .andExpect(jsonPath("$.data.remindWhenIdle").value(false))
                .andExpect(jsonPath("$.data.idleManagerReviewDays").value(1))
                .andExpect(jsonPath("$.data.idleEditorFixDays").value(1))
                .andExpect(jsonPath("$.data.idleClientDays").value(3))
                .andExpect(jsonPath("$.data.reopenAfterClientFeedbackEffective").value(false));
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
                        .content("{\"moveToReviewWhenReady\":false,\"lockStatusForEditors\":true,\"idleClientDays\":5,"
                                + "\"markOverdueAndRemind\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.moveToReviewWhenReady").value(false))
                .andExpect(jsonPath("$.data.lockStatusForEditors").value(true))
                .andExpect(jsonPath("$.data.idleClientDays").value(5));

        List<Map<String, Object>> rows = auditRows(ws);
        assertEquals(3, rows.size());
        assertTrue(rows.stream().allMatch(r -> admin.getId().equals(r.get("actorUserId"))));
        assertTrue(rows.get(0).get("before").toString().contains("\"switch\": \"C1\""), rows.toString());
        assertTrue(rows.get(0).get("after").toString().contains("\"value\": false"), rows.toString());
        assertTrue(rows.get(2).get("before").toString().contains("\"value\": 3"), rows.toString());
        assertTrue(rows.get(2).get("after").toString().contains("\"value\": 5"), rows.toString());

        // The editor still reads the saved values (AC49), and the automations see them at once (AC47).
        mockMvc.perform(get(url(ws)).header("Authorization", bearer(editor)))
                .andExpect(jsonPath("$.data.lockStatusForEditors").value(true));
        assertFalse(automationSwitches.c1(ws.getId()));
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
