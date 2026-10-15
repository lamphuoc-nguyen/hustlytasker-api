package xyz.hustlytasker.crm;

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
import xyz.hustlytasker.crm.repository.ProjectWorkspaceLinkRepository;
import xyz.hustlytasker.task.entity.Task;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Velox project page against real Postgres: the V30 {@code ClientLink} table end to end (CRUD, URL check,
 * cross-profile probe, cascade with the client) and the {@code clientId} filter on the task list (a brand
 * includes its campaigns, a campaign only itself, a foreign client reads as empty).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class CrmClientLinkIntegrationTest {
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

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private ProjectWorkspaceLinkRepository clientLinkRepository;
    @Autowired private TaskRepository taskRepository;

    private record Fixture(Workspace workspace, Profile profile, User admin) {
        String auth(JwtUtil jwt) {
            return "Bearer " + jwt.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion());
        }
    }

    private Fixture newFixture(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name("Links_" + tag + "_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("Links_" + tag + "_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder()
                .username("links_" + tag + "_" + UUID.randomUUID())
                .email(tag + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), admin.getId(), "EDIT_BRIEF");
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), admin.getId(), "EDIT_LINKS");
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), admin.getId(), "EDIT_CONTACTS");
        return new Fixture(ws, profile, admin);
    }

    private Client insertClient(String profileId, String name, Integer parentId) {
        return clientRepository.save(Client.builder()
                .name(name).profileId(profileId).parentId(parentId).status("ACTIVE")
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private Task insertTask(String workspaceId, String title, Integer clientId) {
        return taskRepository.save(Task.builder()
                .title(title).workspaceId(workspaceId).clientId(clientId)
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN)
                .isArchived(false).version(0).build());
    }

    @Test
    void links_createListUpdateDelete_andRejectBadUrls() throws Exception {
        Fixture f = newFixture("crud");
        String auth = f.auth(jwtUtil);
        Client campaign = insertClient(f.profile().getId(), "September campaign",
                insertClient(f.profile().getId(), "Northstar", null).getId());
        String base = "/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/" + campaign.getId() + "/links";

        String created = mockMvc.perform(post(base).with(csrf()).header("Authorization", auth)
                        .contentType("application/json")
                        .content("{\"url\":\" https://drive.google.com/x \",\"label\":\" Footage \",\"access\":\"EDIT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").value("https://drive.google.com/x"))
                .andExpect(jsonPath("$.data.label").value("Footage"))
                .andExpect(jsonPath("$.data.access").value("EDIT"))
                .andReturn().getResponse().getContentAsString();
        String linkId = com.jayway.jsonpath.JsonPath.read(created, "$.data.id");

        mockMvc.perform(put(base + "/" + linkId).with(csrf()).header("Authorization", auth)
                        .contentType("application/json")
                        .content("{\"url\":\"http://moodboard.example.com\",\"label\":\"Moodboard\",\"access\":\"VIEW\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.label").value("Moodboard"));

        mockMvc.perform(get(base).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].url").value("http://moodboard.example.com"))
                .andExpect(jsonPath("$.data[0].access").value("VIEW"));

        for (String bad : List.of("javascript:alert(1)", "ftp://files.example.com", "not a url", "https://")) {
            mockMvc.perform(post(base).with(csrf()).header("Authorization", auth)
                            .contentType("application/json")
                            .content("{\"url\":\"" + bad + "\",\"label\":\"x\",\"access\":\"VIEW\"}"))
                    .andExpect(status().isBadRequest());
        }

        mockMvc.perform(delete(base + "/" + linkId).with(csrf()).header("Authorization", auth))
                .andExpect(status().isOk());
        mockMvc.perform(get(base).header("Authorization", auth))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void links_anotherProfilesLinkReadsAsMissing_andDieWithTheirClient() throws Exception {
        Fixture mine = newFixture("mine");
        Fixture theirs = newFixture("theirs");
        Client theirClient = insertClient(theirs.profile().getId(), "Theirs", null);
        String theirBase = "/api/v1/workspaces/" + theirs.workspace().getId() + "/crm/clients/" + theirClient.getId() + "/links";
        String created = mockMvc.perform(post(theirBase).with(csrf()).header("Authorization", theirs.auth(jwtUtil))
                        .contentType("application/json")
                        .content("{\"url\":\"https://example.com\",\"label\":\"Ref\",\"access\":\"VIEW\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String linkId = com.jayway.jsonpath.JsonPath.read(created, "$.data.id");

        // Through my own workspace, their client id is simply not in my profile.
        Client myClient = insertClient(mine.profile().getId(), "Mine", null);
        mockMvc.perform(delete("/api/v1/workspaces/" + mine.workspace().getId() + "/crm/clients/" + theirClient.getId()
                        + "/links/" + linkId).with(csrf()).header("Authorization", mine.auth(jwtUtil)))
                .andExpect(status().isNotFound());
        // And their link id under my own client is a missing link, not someone else's.
        mockMvc.perform(delete("/api/v1/workspaces/" + mine.workspace().getId() + "/crm/clients/" + myClient.getId()
                        + "/links/" + linkId).with(csrf()).header("Authorization", mine.auth(jwtUtil)))
                .andExpect(status().isNotFound());
        assertTrue(clientLinkRepository.findById(linkId).isPresent());

        // ON DELETE CASCADE: removing the client row removes its links.
        clientRepository.deleteById(theirClient.getId());
        assertTrue(clientLinkRepository.findById(linkId).isEmpty());
    }

    // V31 — brief round-trips, stamps who/when, blank clears, and stays out of the getClients list payload.
    @Test
    void brief_setReadClear_andNotInClientList() throws Exception {
        Fixture f = newFixture("brief");
        String auth = f.auth(jwtUtil);
        Client project = insertClient(f.profile().getId(), "Northstar", null);
        String url = "/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/" + project.getId() + "/brief";

        mockMvc.perform(get(url).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.brief").doesNotExist());

        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth)
                        .contentType("application/json")
                        .content("{\"baseRevision\":0,\"brief\":\"<h2>Goals</h2><p>Three cutdowns</p>\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.brief").value("<h2>Goals</h2><p>Three cutdowns</p>"))
                .andExpect(jsonPath("$.data.updatedById").value(f.admin().getId()))
                .andExpect(jsonPath("$.data.updatedAt").exists());

        mockMvc.perform(get("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].brief").doesNotExist());

        mockMvc.perform(put(url).with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"baseRevision\":1,\"brief\":\"   \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.brief").doesNotExist());
    }

    @Test
    void taskList_clientFilter_brandIncludesCampaigns_foreignClientIsEmpty() throws Exception {
        Fixture f = newFixture("tasks");
        String auth = f.auth(jwtUtil);
        String ws = f.workspace().getId();
        Client brand = insertClient(f.profile().getId(), "Northstar", null);
        Client campaign = insertClient(f.profile().getId(), "September", brand.getId());
        Client otherBrand = insertClient(f.profile().getId(), "Lumen", null);
        Client foreign = insertClient(newFixture("foreign").profile().getId(), "Foreign", null);

        Task onBrand = insertTask(ws, "Brand task", brand.getId());
        Task onCampaign = insertTask(ws, "Campaign task", campaign.getId());
        insertTask(ws, "Other brand task", otherBrand.getId());
        insertTask(ws, "No client task", null);

        String brandJson = mockMvc.perform(get("/api/v1/workspaces/" + ws + "/tasks?clientId=" + brand.getId())
                        .header("Authorization", auth))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> brandIds = com.jayway.jsonpath.JsonPath.read(brandJson, "$.data.content[*].id");
        assertEquals(2, brandIds.size());
        assertTrue(brandIds.containsAll(List.of(onBrand.getId(), onCampaign.getId())));

        mockMvc.perform(get("/api/v1/workspaces/" + ws + "/tasks?clientId=" + campaign.getId())
                        .header("Authorization", auth))
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].id").value(onCampaign.getId()));

        mockMvc.perform(get("/api/v1/workspaces/" + ws + "/tasks?clientId=" + foreign.getId())
                        .header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(0));

        // No filter: unchanged behaviour — all four.
        mockMvc.perform(get("/api/v1/workspaces/" + ws + "/tasks").header("Authorization", auth))
                .andExpect(jsonPath("$.data.content.length()").value(4));
    }
}
