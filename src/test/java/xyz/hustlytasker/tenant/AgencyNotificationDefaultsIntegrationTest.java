package xyz.hustlytasker.tenant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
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
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-E18 against real Postgres: the agency matrix shows which cells have a send behind them, only admins change it,
 * and switching "Task assigned" off really changes what an assignment sends — in-app off keeps the row out of the
 * inbox (the email still has its row), both off sends nothing.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class AgencyNotificationDefaultsIntegrationTest {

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

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private NotificationRepository notificationRepository;

    private User user(Profile profile, Workspace ws, ProfileRole profileRole, WorkspaceRole wsRole) {
        String username = "nd_" + UUID.randomUUID();
        User u = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(u.getId()).profileId(profile.getId()).role(profileRole).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(u.getId()).workspaceId(ws.getId()).role(wsRole).build());
        return u;
    }

    private String auth(User u) {
        return "Bearer " + jwtUtil.generateAccessToken(u.getId(), u.getRole().name(), u.getSessionVersion());
    }

    private void assign(Workspace ws, User admin, User editor) throws Exception {
        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tasks").with(csrf()).header("Authorization", auth(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T " + UUID.randomUUID() + "\",\"assigneeId\":\"" + editor.getId() + "\"}"))
                .andExpect(status().isOk());
    }

    private List<Notification> assignedTo(User u) {
        return notificationRepository.findAll().stream()
                .filter(n -> u.getId().equals(n.getUserId()) && n.getType() == NotificationType.TASK_ASSIGNED).toList();
    }

    @Test
    void theMatrixIsEnforcedWhereASendExists() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("ND_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("ND_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = user(profile, ws, ProfileRole.ADMIN, WorkspaceRole.ADMIN);
        User editor = user(profile, ws, ProfileRole.USER, WorkspaceRole.MEMBER);
        String url = "/api/v1/profiles/" + profile.getId() + "/notification-defaults";

        // W5-A (§11): every event that sends × 4 channels; only real sends are available; everything starts on. Staff
        // never get Slack/WhatsApp. Locked rows (a failed cut, V7 revoke, E1/E1b, overdue, reminders, T5) are shown on.
        mockMvc.perform(get(url).header("Authorization", auth(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(AgencyNotificationEvent.values().length * 4))
                .andExpect(jsonPath("$.data[?(@.event == 'TASK_ASSIGNED' && @.channel == 'EMAIL')].available").value(true))
                .andExpect(jsonPath("$.data[?(@.event == 'TASK_ASSIGNED' && @.channel == 'EMAIL')].enabled").value(true))
                .andExpect(jsonPath("$.data[?(@.event == 'TASK_ASSIGNED' && @.channel == 'EMAIL')].locked").value(false))
                // AC6 (11-4) and 11-1 now send: their cells are real.
                .andExpect(jsonPath("$.data[?(@.event == 'INTERNAL_CHANGES_REQUESTED' && @.channel == 'IN_APP')].available").value(true))
                .andExpect(jsonPath("$.data[?(@.event == 'INTERNAL_CHANGES_REQUESTED' && @.channel == 'EMAIL')].available").value(true))
                .andExpect(jsonPath("$.data[?(@.event == 'INTERNAL_REVIEW_REQUESTED' && @.channel == 'EMAIL')].available").value(true))
                .andExpect(jsonPath("$.data[?(@.event == 'VERSION_READY' && @.channel == 'IN_APP')].available").value(true))
                .andExpect(jsonPath("$.data[?(@.event == 'CLIENT_LINK_REVOKED' && @.channel == 'EMAIL')].locked").value(true))
                .andExpect(jsonPath("$.data[?(@.event == 'CLIENT_LINK_REVOKED' && @.channel == 'EMAIL')].enabled").value(true))
                .andExpect(jsonPath("$.data[?(@.event == 'SUBMITTED_WITHOUT_START' && @.channel == 'IN_APP')].locked").value(true))
                .andExpect(jsonPath("$.data[?(@.event == 'TASK_OVERDUE' && @.channel == 'IN_APP')].locked").value(true))
                .andExpect(jsonPath("$.data[?(@.event == 'TASK_ASSIGNED' && @.channel == 'SLACK')].available").value(false))
                .andExpect(jsonPath("$.data[?(@.event == 'CLIENT_FEEDBACK_RECEIVED' && @.channel == 'WHATSAPP')].available").value(false));

        // §7.5: a mandatory notice can never be switched off — the request is refused and the row stays on.
        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"CLIENT_LINK_REVOKED\":{\"IN_APP\":false}}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"SUBMITTED_WITHOUT_START\":{\"EMAIL\":false}}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(url).header("Authorization", auth(editor)))
                .andExpect(jsonPath("$.data[?(@.event == 'CLIENT_LINK_REVOKED' && @.channel == 'IN_APP')].enabled").value(true));

        // Only agency admins change it; a cell with no send can't be switched.
        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth(editor)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"TASK_ASSIGNED\":{\"EMAIL\":false}}"))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"TASK_ASSIGNED\":{\"SLACK\":true}}"))
                .andExpect(status().isBadRequest());

        // Default: the assignment lands in the inbox.
        assign(ws, admin, editor);
        assertEquals(1, assignedTo(editor).size());
        assertTrue(!assignedTo(editor).get(0).isArchived());

        // In-app off, email on: the row exists for the email but stays out of the inbox.
        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"TASK_ASSIGNED\":{\"IN_APP\":false,\"EMAIL\":true}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.event == 'TASK_ASSIGNED' && @.channel == 'IN_APP')].enabled").value(false));
        assign(ws, admin, editor);
        List<Notification> rows = assignedTo(editor);
        assertEquals(2, rows.size());
        assertEquals(1, rows.stream().filter(n -> n.isArchived() && n.isRead()).count());

        // Both off: nothing at all.
        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"TASK_ASSIGNED\":{\"EMAIL\":false}}"))
                .andExpect(status().isOk());
        assign(ws, admin, editor);
        assertEquals(2, assignedTo(editor).size());
    }
}
