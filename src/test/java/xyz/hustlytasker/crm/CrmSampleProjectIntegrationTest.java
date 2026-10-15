package xyz.hustlytasker.crm;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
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
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.ProjectFolderRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-E03 against real Postgres: the example brand arrives with its campaign, brief, folders and a task of every kind;
 * it never takes a real brand's name, is made once per agency, is not the agency's client for the checklist, and goes
 * to Trash like any brand.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class CrmSampleProjectIntegrationTest {
    @Autowired org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;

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
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ProjectFolderRepository folderRepository;

    @Test
    void theSampleProjectShowsEveryKindOfWork() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("Sample_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("Sample_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username("sample_" + UUID.randomUUID())
                .email("sample" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), admin.getId(), "EDIT_BRIEF");
        String auth = "Bearer " + jwtUtil.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion());
        String clients = "/api/v1/workspaces/" + ws.getId() + "/crm/clients";
        String sample = "/api/v1/workspaces/" + ws.getId() + "/crm/sample-project";

        // The agency already has a real Northstar Studio — the example must not take its name.
        mockMvc.perform(post(clients).with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"name\":\"Northstar Studio\"}"))
                .andExpect(status().isOk());

        String body = mockMvc.perform(post(sample).with(csrf()).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created").value(true))
                .andReturn().getResponse().getContentAsString();
        Integer brandId = com.jayway.jsonpath.JsonPath.read(body, "$.data.brandId");
        Integer projectId = com.jayway.jsonpath.JsonPath.read(body, "$.data.projectId");

        mockMvc.perform(get(clients).header("Authorization", auth))
                .andExpect(jsonPath("$.data[?(@.id == " + brandId + ")].name").value("Northstar Studio (sample)"))
                .andExpect(jsonPath("$.data[?(@.id == " + brandId + ")].sample").value(true))
                .andExpect(jsonPath("$.data[?(@.id == " + brandId + ")].subsidiaries[0].name").value("September campaign"))
                .andExpect(jsonPath("$.data[?(@.name == 'Northstar Studio')].sample").value(false));
        mockMvc.perform(get(clients + "/" + projectId + "/brief").header("Authorization", auth))
                .andExpect(jsonPath("$.data.brief").isNotEmpty());
        assertEquals(List.of("Production", "Client revisions"),
                folderRepository.findByWorkspaceIdAndClientIdOrderBySortOrderAscNameAsc(ws.getId(), projectId)
                        .stream().map(f -> f.getName()).toList());

        Map<String, Task> tasks = taskRepository.findAll().stream()
                .filter(t -> projectId.equals(t.getClientId()))
                .collect(Collectors.toMap(Task::getTitle, Function.identity()));
        assertEquals(5, tasks.size());
        assertEquals(TaskKind.PARENT, tasks.get("Campaign main video").getKind());
        assertEquals(TaskKind.MEDIA, tasks.get("Client testimonial").getKind());
        Task brief = tasks.get("September campaign brief");
        assertEquals(TaskKind.DOCUMENT, brief.getKind());
        assertNotNull(brief.getDocument());
        assertEquals(TaskStatusCatalog.ASSIGNED, tasks.get("Launch opening clip A").getStatus());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, tasks.get("Client testimonial").getStatus());
        assertNotNull(tasks.get("Launch opening clip B").getProjectFolderId());
        tasks.values().forEach(t -> {
            assertEquals(admin.getId(), t.getAssigneeId());
            assertNull(t.getDeadline(), "example work never goes overdue");
        });

        // Once per agency: asking again opens the same example.
        mockMvc.perform(post(sample).with(csrf()).header("Authorization", auth))
                .andExpect(jsonPath("$.data.created").value(false))
                .andExpect(jsonPath("$.data.brandId").value(brandId));

        // The example isn't the agency's client, and isn't offered to continue with.
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/onboarding").header("Authorization", auth))
                .andExpect(jsonPath("$.data.brandId").value(org.hamcrest.Matchers.not(brandId)))
                .andExpect(jsonPath("$.data.taskId").doesNotExist());

        // Removed like any brand — and then a fresh one can be made.
        mockMvc.perform(delete(clients + "/" + brandId).with(csrf()).header("Authorization", auth))
                .andExpect(status().isOk());
        String again = mockMvc.perform(post(sample).with(csrf()).header("Authorization", auth))
                .andExpect(jsonPath("$.data.created").value(true))
                .andReturn().getResponse().getContentAsString();
        assertNotEquals(brandId, com.jayway.jsonpath.JsonPath.<Integer>read(again, "$.data.brandId"));
    }
}
