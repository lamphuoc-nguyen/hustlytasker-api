package xyz.hustlytasker.task;

import tools.jackson.databind.ObjectMapper;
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
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.Map;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F05 F5 — IDOR cho 3 endpoint marketplace mới, cùng khuôn G6/G3 của F02-F04: workspace/task thật
 * nhưng thuộc người khác phải trả về CÙNG một response (byte-identical) với 1 UUID ngẫu nhiên.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskMarketplaceIdorIntegrationTest {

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
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ObjectMapper objectMapper;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String username) {
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com").role(UserRole.USER).sessionVersion(0).build());
    }

    private Workspace newWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
    }

    @Test
    void marketplaceListEndpoint_foreignWorkspaceVsRandomUuid_returnsSameGenericResponse() throws Exception {
        User intruder = newUser("mkt_idor_intruder_" + UUID.randomUUID());
        Workspace intruderWs = newWorkspace();
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(intruder.getId()).workspaceId(intruderWs.getId()).role(WorkspaceRole.ADMIN).build());

        Workspace victimWs = newWorkspace();
        String foreignWorkspaceId = victimWs.getId();
        String randomWorkspaceId = UUID.randomUUID().toString();
        String token = bearerFor(intruder);

        verifyIdorProtection(
                get("/api/v1/workspaces/" + foreignWorkspaceId + "/marketplace/tasks").header("Authorization", token),
                get("/api/v1/workspaces/" + randomWorkspaceId + "/marketplace/tasks").header("Authorization", token),
                403, 1103
        );
    }

    @Test
    void claimAndReturnEndpoints_foreignTaskIdVsRandomUuid_returnsSameGeneric404Response() throws Exception {
        User intruder = newUser("mkt_idor_task_intruder_" + UUID.randomUUID());
        Workspace intruderWs = newWorkspace();
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(intruder.getId()).workspaceId(intruderWs.getId()).role(WorkspaceRole.ADMIN).build());

        Workspace victimWs = newWorkspace();
        User victim = newUser("mkt_idor_victim_" + UUID.randomUUID());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(victim.getId()).workspaceId(victimWs.getId()).role(WorkspaceRole.MEMBER).build());
        Task victimTask = taskRepository.save(Task.builder()
                .title("Victim task").workspaceId(victimWs.getId()).profileId(victimWs.getProfileId())
                .status(TaskStatusCatalog.ASSIGNED).assigneeId(victim.getId())
                .claimSource(ClaimSource.MARKET).claimedAt(java.time.LocalDateTime.now())
                .isArchived(false).version(0).build());

        String foreignTaskId = victimTask.getId();
        String randomTaskId = UUID.randomUUID().toString();
        String token = bearerFor(intruder);
        String body = objectMapper.writeValueAsString(Map.of("version", 0));

        verifyIdorProtection(
                post("/api/v1/tasks/" + foreignTaskId + "/claim").with(csrf()).header("Authorization", token)
                        .contentType("application/json").content(body),
                post("/api/v1/tasks/" + randomTaskId + "/claim").with(csrf()).header("Authorization", token)
                        .contentType("application/json").content(body),
                404, 1125
        );

        verifyIdorProtection(
                post("/api/v1/tasks/" + foreignTaskId + "/return").with(csrf()).header("Authorization", token)
                        .contentType("application/json").content(body),
                post("/api/v1/tasks/" + randomTaskId + "/return").with(csrf()).header("Authorization", token)
                        .contentType("application/json").content(body),
                404, 1125
        );
    }

    private void verifyIdorProtection(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder requestForForeign,
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder requestForRandom,
            int expectedHttpStatus,
            int expectedErrorCode
    ) throws Exception {
        var resultForeign = mockMvc.perform(requestForForeign)
                .andExpect(status().is(expectedHttpStatus))
                .andReturn();
        var resultRandom = mockMvc.perform(requestForRandom)
                .andExpect(status().is(expectedHttpStatus))
                .andReturn();

        String contentForeign = resultForeign.getResponse().getContentAsString();
        String contentRandom = resultRandom.getResponse().getContentAsString();

        Assertions.assertTrue(contentForeign.contains("\"code\":" + expectedErrorCode),
                "Phản hồi phải chứa mã lỗi " + expectedErrorCode + " nhưng nhận được: " + contentForeign);
        Assertions.assertEquals(contentForeign, contentRandom,
                "Phản hồi khi dùng ID ngoại lai và ID ngẫu nhiên phải giống hệt nhau từng byte.");
    }
}
