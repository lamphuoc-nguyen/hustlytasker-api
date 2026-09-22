package xyz.hustlytasker.onboarding;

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
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.portal.sharelink.ClientShareLinkAdminService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** VX-E02: the checklist reads real work — nothing is ticked until it has happened, and only for the agency's team. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class OnboardingIntegrationTest {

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
    @Autowired private ClientRepository clientRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ClientShareLinkAdminService linkAdmin;

    private User member(Profile profile, ProfileRole role) {
        User user = userRepository.save(User.builder().username("ob_" + UUID.randomUUID())
                .email("ob" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(role).build());
        return user;
    }

    private String auth(User u) {
        return "Bearer " + jwtUtil.generateAccessToken(u.getId(), u.getRole().name(), u.getSessionVersion());
    }

    @Test
    void theChecklistFollowsTheWork() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("OB_" + UUID.randomUUID()).build());
        User owner = member(agency, ProfileRole.OWNER);
        User clientUser = member(agency, ProfileRole.CLIENT);
        Workspace ws = workspaceRepository.save(Workspace.builder().name("OB_" + UUID.randomUUID())
                .profileId(agency.getId()).status(WorkspaceStatus.ACTIVE).build());
        String url = "/api/v1/profiles/" + agency.getId() + "/onboarding";

        mockMvc.perform(get(url).header("Authorization", auth(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.brand").value(false))
                .andExpect(jsonPath("$.data.deliverable").value(false))
                .andExpect(jsonPath("$.data.clientAccess").value(false))
                .andExpect(jsonPath("$.data.clientFeedback").value(false))
                .andExpect(jsonPath("$.data.brandId").doesNotExist());
        mockMvc.perform(get(url).header("Authorization", auth(clientUser))).andExpect(status().is4xxClientError());

        Client brand = clientRepository.save(Client.builder().name("Northstar").profileId(agency.getId()).status("ACTIVE")
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3).depositBalance(BigDecimal.ZERO)
                .updatedAt(LocalDateTime.now()).build());
        Task task = taskRepository.save(Task.builder().title("Launch clip").workspaceId(ws.getId()).clientId(brand.getId())
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).isArchived(false).isPenalized(false).version(0).build());
        linkAdmin.createClientShareLink(brand.getId(), agency.getId(), owner.getId());

        mockMvc.perform(get(url).header("Authorization", auth(owner)))
                .andExpect(jsonPath("$.data.brand").value(true))
                .andExpect(jsonPath("$.data.brandId").value(brand.getId()))
                .andExpect(jsonPath("$.data.taskId").value(task.getId()))
                .andExpect(jsonPath("$.data.clientAccess").value(true))
                .andExpect(jsonPath("$.data.clientFeedback").value(false));

        // The client's first decision completes the round.
        task.setClientReviewedAt(LocalDateTime.now());
        taskRepository.save(task);
        mockMvc.perform(get(url).header("Authorization", auth(owner)))
                .andExpect(jsonPath("$.data.clientFeedback").value(true));
    }
}
