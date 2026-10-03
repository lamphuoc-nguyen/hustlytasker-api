package xyz.hustlytasker.crm;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockMultipartFile;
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
import xyz.hustlytasker.crm.repository.ClientLinkRepository;
import xyz.hustlytasker.media.service.ImageVariant;
import xyz.hustlytasker.media.service.MediaService;
import xyz.hustlytasker.portal.sharelink.ClientShareLinkAdminService;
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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-E01 against real Postgres: a brand is created as a client's or the agency's own; an internal brand gets no portal
 * link and no client conversation; a brand with a live link can't become internal; and a brand has an image.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class CrmBrandIntegrationTest {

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
    // The image pipeline itself is tested on its own (ImageMagick*Test); here only where its URL lands.
    @MockitoBean private MediaService mediaService;

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientShareLinkAdminService linkAdmin;
    @Autowired private ClientRepository clientRepository;
    @Autowired private TaskRepository taskRepository;

    /**
     * VX-NAV-TIMELINE — a project's own period: both dates or neither, end never before start, and clearing both
     * puts it back to automatic (described by its tasks' deadlines instead).
     */
    @Test
    void aProjectsTimelineIsBothDatesOrNeitherAndNeverBackwards() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("Timeline_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("Timeline_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username("tl_" + UUID.randomUUID())
                .email("tl" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        String auth = "Bearer " + jwtUtil.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion());
        String clients = "/api/v1/workspaces/" + ws.getId() + "/crm/clients";

        // A brand created without dates is automatic.
        String brand = mockMvc.perform(post(clients).with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"name\":\"Northstar\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.startDate").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        Integer brandId = com.jayway.jsonpath.JsonPath.read(brand, "$.data.id");

        // Created WITH a period, on a campaign under it.
        String campaign = mockMvc.perform(post(clients).with(csrf()).header("Authorization", auth)
                        .contentType("application/json")
                        .content("{\"name\":\"September campaign\",\"parentId\":" + brandId
                                + ",\"startDate\":\"2026-09-01\",\"endDate\":\"2026-09-30\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.startDate").value("2026-09-01"))
                .andExpect(jsonPath("$.data.endDate").value("2026-09-30"))
                .andReturn().getResponse().getContentAsString();
        Integer campaignId = com.jayway.jsonpath.JsonPath.read(campaign, "$.data.id");

        String timeline = clients + "/" + campaignId + "/timeline";
        // Backwards, and half a period: both refused, and neither is written.
        mockMvc.perform(patch(timeline).with(csrf()).header("Authorization", auth).contentType("application/json")
                        .content("{\"startDate\":\"2026-09-30\",\"endDate\":\"2026-09-01\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1411));
        mockMvc.perform(patch(timeline).with(csrf()).header("Authorization", auth).contentType("application/json")
                        .content("{\"startDate\":\"2026-10-01\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1411));
        mockMvc.perform(get(clients).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].subsidiaries[0].startDate").value("2026-09-01"));

        // Moved, then cleared back to automatic.
        mockMvc.perform(patch(timeline).with(csrf()).header("Authorization", auth).contentType("application/json")
                        .content("{\"startDate\":\"2026-10-01\",\"endDate\":\"2026-10-31\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.endDate").value("2026-10-31"));
        mockMvc.perform(patch(timeline).with(csrf()).header("Authorization", auth).contentType("application/json")
                        .content("{\"startDate\":null,\"endDate\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.startDate").doesNotExist())
                .andExpect(jsonPath("$.data.endDate").doesNotExist());
    }

    @Test
    void internalBrandsStayInternalAndBrandsHaveAnImage() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("Brand_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("Brand_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username("brand_" + UUID.randomUUID())
                .email("brand" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        String auth = "Bearer " + jwtUtil.generateAccessToken(admin.getId(), admin.getRole().name(), admin.getSessionVersion());
        String clients = "/api/v1/workspaces/" + ws.getId() + "/crm/clients";

        String internal = mockMvc.perform(post(clients).with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"name\":\"Velox Internal\",\"brandKind\":\"INTERNAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.brandKind").value("INTERNAL"))
                .andReturn().getResponse().getContentAsString();
        Integer internalId = com.jayway.jsonpath.JsonPath.read(internal, "$.data.id");
        String client = mockMvc.perform(post(clients).with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"name\":\"Northstar Studio\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.brandKind").value("CLIENT"))
                .andReturn().getResponse().getContentAsString();
        Integer clientId = com.jayway.jsonpath.JsonPath.read(client, "$.data.id");

        // No portal link for an internal brand, and no client conversation.
        mockMvc.perform(post(clients + "/" + internalId + "/share-links").with(csrf()).header("Authorization", auth))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1394));
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/discussions/channels/client:" + internalId)
                        .header("Authorization", auth))
                .andExpect(status().isNotFound());

        // A client brand with a live link can't become internal until the link is revoked.
        ClientShareLinkAdminService.CreatedShareLink link =
                linkAdmin.createClientShareLink(clientId, profile.getId(), admin.getId());
        mockMvc.perform(patch(clients + "/" + clientId + "/brand-kind").with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"kind\":\"INTERNAL\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1395));
        linkAdmin.revokeClientShareLink(link.view().id(), profile.getId(), admin.getId());
        mockMvc.perform(patch(clients + "/" + clientId + "/brand-kind").with(csrf()).header("Authorization", auth)
                        .contentType("application/json").content("{\"kind\":\"INTERNAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.brandKind").value("INTERNAL"));

        // The image: stored through the pipeline, then removable.
        when(mediaService.storeImage(eq(ImageVariant.CLIENT_LOGO), any(), any())).thenReturn("https://cdn.example/client-logo.webp");
        mockMvc.perform(multipart(clients + "/" + internalId + "/logo")
                        .file(new MockMultipartFile("file", "logo.png", "image/png", new byte[]{1, 2, 3}))
                        .with(csrf()).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.logoUrl").value("https://cdn.example/client-logo.webp"));
        mockMvc.perform(delete(clients + "/" + internalId + "/logo").with(csrf()).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.logoUrl").doesNotExist());
    }

    /**
     * Editor scope: the Projects tree is readable by a workspace MEMBER, but holds only the projects one of their live
     * tasks belongs to, under those projects' brands — another brand, or a sibling campaign, isn't there. An editor with
     * no task sees an empty tree; an admin sees everything.
     */
    @Test
    void anEditorsProjectsTreeHoldsOnlyTheirProjectUnderItsBrand() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("Scope_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("Scope_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = scopeUser(ws, WorkspaceRole.ADMIN);
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        User editor = scopeUser(ws, WorkspaceRole.MEMBER);
        User idle = scopeUser(ws, WorkspaceRole.MEMBER);

        Client northstar = scopeClient(profile, "Northstar", null);
        Client september = scopeClient(profile, "September campaign", northstar.getId());
        scopeClient(profile, "October campaign", northstar.getId());
        Client other = scopeClient(profile, "Other brand", null);
        taskRepository.save(Task.builder().title("Cut_" + UUID.randomUUID()).workspaceId(ws.getId())
                .clientId(september.getId()).assigneeId(editor.getId()).status(TaskStatusCatalog.IN_PROGRESS)
                .isArchived(false).isPenalized(false).version(0).build());
        // A task of another brand that isn't theirs doesn't open it.
        taskRepository.save(Task.builder().title("Else_" + UUID.randomUUID()).workspaceId(ws.getId())
                .clientId(other.getId()).assigneeId(idle.getId()).status(TaskStatusCatalog.IN_PROGRESS)
                .isArchived(true).isPenalized(false).version(0).build());
        String clients = "/api/v1/workspaces/" + ws.getId() + "/crm/clients";

        mockMvc.perform(get(clients).header("Authorization", bearer(editor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(northstar.getId()))
                .andExpect(jsonPath("$.data[0].subsidiaries.length()").value(1))
                .andExpect(jsonPath("$.data[0].subsidiaries[0].id").value(september.getId()));
        // Their only task in "Other brand" is archived: no live task, no project.
        mockMvc.perform(get(clients).header("Authorization", bearer(idle)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get(clients).header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[?(@.id == " + northstar.getId() + ")].subsidiaries.length()").value(2));
    }

    private User scopeUser(Workspace ws, WorkspaceRole role) {
        User user = userRepository.save(User.builder().username("scope_" + UUID.randomUUID())
                .email("scope" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private Client scopeClient(Profile profile, String name, Integer parentId) {
        return clientRepository.save(Client.builder().name(name + "_" + UUID.randomUUID()).profileId(profile.getId())
                .parentId(parentId).status("ACTIVE").tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
