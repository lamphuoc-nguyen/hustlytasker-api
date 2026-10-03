package xyz.hustlytasker.discussion;

import com.jayway.jsonpath.JsonPath;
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
import xyz.hustlytasker.discussion.entity.ProjectMessage;
import xyz.hustlytasker.discussion.repository.ProjectMessageRepository;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-D29 project discussion against real Postgres: team-only access, mentions notify, task references must belong to
 * the project (its campaigns included), unread counts, polling with {@code after}, and author-only delete.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ProjectDiscussionIntegrationTest {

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
    @Autowired private ClientRepository clientRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private ProjectMessageRepository messageRepository;
    @Autowired private ClientShareLinkAdminService linkAdmin;

    private User member(Profile profile, ProfileRole role, String name) {
        User user = userRepository.save(User.builder().username("pd_" + UUID.randomUUID()).displayName(name)
                .email("pd" + UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(user.getId()).profileId(profile.getId()).role(role).build());
        return user;
    }

    private String auth(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private Client client(Profile profile, String name, Integer parentId) {
        return clientRepository.save(Client.builder().name(name).profileId(profile.getId()).parentId(parentId)
                .status("ACTIVE").tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private Task task(Workspace ws, Client client) {
        return task(ws, client, null);
    }

    /** Editor scope: a teammate below ADMIN only opens the team channel of a project they have a live task in. */
    private Task task(Workspace ws, Client client, User assignee) {
        return taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).workspaceId(ws.getId())
                .clientId(client.getId())
                .assigneeId(assignee == null ? null : assignee.getId())
                .status(assignee == null ? TaskStatusCatalog.WAITING_FOR_ASSIGN : TaskStatusCatalog.IN_PROGRESS)
                .isArchived(false).isPenalized(false).version(0).build());
    }

    private static String message(String body, String mentionId, String taskId) {
        return "{\"body\":\"" + body + "\""
                + (mentionId == null ? "" : ",\"mentionIds\":[\"" + mentionId + "\"]")
                + (taskId == null ? "" : ",\"taskIds\":[\"" + taskId + "\"]") + "}";
    }

    @Test
    void theTeamTalksAboutAProjectWithMentionsAndTaskReferences() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("PD_" + UUID.randomUUID()).build());
        User minh = member(agency, ProfileRole.USER, "Minh Le");
        User an = member(agency, ProfileRole.USER, "An Nguyen");
        User clientUser = member(agency, ProfileRole.CLIENT, "Client person");
        User outsider = member(profileRepository.save(Profile.builder().name("PDx_" + UUID.randomUUID()).build()),
                ProfileRole.OWNER, "Outsider");
        Workspace ws = workspaceRepository.save(Workspace.builder().name("PD_" + UUID.randomUUID())
                .profileId(agency.getId()).status(WorkspaceStatus.ACTIVE).build());
        Client brand = client(agency, "Northstar", null);
        Client campaign = client(agency, "September campaign", brand.getId());
        Client other = client(agency, "Other brand", null);
        // Minh and An are editors (USER): each has a task in the campaign, which opens the campaign's brand channel.
        Task clip = task(ws, campaign, minh);
        task(ws, campaign, an);
        Task elsewhere = task(ws, other);
        User newcomer = member(agency, ProfileRole.USER, "New Editor");

        String base = "/api/v1/profiles/" + agency.getId() + "/projects/" + brand.getId() + "/discussion";

        mockMvc.perform(get(base).header("Authorization", auth(minh)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.projectName").value("Northstar"))
                .andExpect(jsonPath("$.data.messages.length()").value(0));
        // Editor scope: a teammate with no task in the project doesn't find its channel (same 404 as a missing one)...
        mockMvc.perform(get(base).header("Authorization", auth(newcomer)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1393));
        mockMvc.perform(post(base + "/messages").with(csrf()).header("Authorization", auth(newcomer))
                        .contentType("application/json").content(message("Hello?", null, null)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1393));
        // ...and opens it once a task of the project (a campaign's, here) is assigned to them.
        Task newcomersTask = task(ws, campaign, newcomer);
        mockMvc.perform(get(base).header("Authorization", auth(newcomer)))
                .andExpect(status().isOk());
        // An archived task no longer counts: the channel closes again.
        newcomersTask.setIsArchived(true);
        taskRepository.save(newcomersTask);
        mockMvc.perform(get(base).header("Authorization", auth(newcomer)))
                .andExpect(status().isNotFound());
        // Team only: a client-role member and another agency are refused.
        mockMvc.perform(get(base).header("Authorization", auth(clientUser))).andExpect(status().is4xxClientError());
        mockMvc.perform(get(base).header("Authorization", auth(outsider))).andExpect(status().is4xxClientError());

        // A campaign's task can be referenced from its brand's discussion; another brand's can't.
        mockMvc.perform(post(base + "/messages").with(csrf()).header("Authorization", auth(minh))
                        .contentType("application/json").content(message("See this", null, elsewhere.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1390));
        String sent = mockMvc.perform(post(base + "/messages").with(csrf()).header("Authorization", auth(minh))
                        .contentType("application/json").content(message("Can you check the hook?", an.getId(), clip.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mine").value(true))
                .andExpect(jsonPath("$.data.mentions[0].name").value("An Nguyen"))
                .andExpect(jsonPath("$.data.tasks[0].title").value(clip.getTitle()))
                .andExpect(jsonPath("$.data.tasks[0].available").value(true))
                .andReturn().getResponse().getContentAsString();
        String messageId = JsonPath.read(sent, "$.data.id");
        String sentAt = JsonPath.read(sent, "$.data.createdAt");

        // An was mentioned: notified, and one unread; Minh (the author) has none.
        assertThat(notificationRepository.findAll().stream()
                .filter(n -> an.getId().equals(n.getUserId()) && n.getType() == NotificationType.DISCUSSION_MENTION))
                .hasSize(1);
        mockMvc.perform(get(base + "/unread").header("Authorization", auth(an)))
                .andExpect(jsonPath("$.data.count").value(1));
        mockMvc.perform(get(base + "/unread").header("Authorization", auth(minh)))
                .andExpect(jsonPath("$.data.count").value(0));

        // Polling from the last message seen returns it again (the dock drops ids it has) and nothing older.
        mockMvc.perform(get(base).param("after", sentAt).header("Authorization", auth(an)))
                .andExpect(jsonPath("$.data.messages.length()").value(1))
                .andExpect(jsonPath("$.data.messages[0].mine").value(false));
        mockMvc.perform(post(base + "/read").with(csrf()).header("Authorization", auth(an)))
                .andExpect(status().isOk());
        mockMvc.perform(get(base + "/unread").header("Authorization", auth(an)))
                .andExpect(jsonPath("$.data.count").value(0));

        // Blank messages are refused; only the author deletes.
        mockMvc.perform(post(base + "/messages").with(csrf()).header("Authorization", auth(an))
                        .contentType("application/json").content(message("   ", null, null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1392));
        mockMvc.perform(delete(base + "/messages/" + messageId).with(csrf()).header("Authorization", auth(an)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1391));
        mockMvc.perform(delete(base + "/messages/" + messageId).with(csrf()).header("Authorization", auth(minh)))
                .andExpect(status().isOk());
        mockMvc.perform(get(base).header("Authorization", auth(an)))
                .andExpect(jsonPath("$.data.messages.length()").value(0));

        // Another agency's project id through this agency's path is simply not found.
        Profile otherAgency = profileRepository.save(Profile.builder().name("PDo_" + UUID.randomUUID()).build());
        Client foreign = client(otherAgency, "Foreign", null);
        mockMvc.perform(get("/api/v1/profiles/" + agency.getId() + "/projects/" + foreign.getId() + "/discussion")
                        .header("Authorization", auth(minh)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1388));
    }

    /**
     * VX-D30: direct messages stay between the two; a brand's client conversation is shared with its portal (a Viewer
     * link reads, a Commenter link writes, signed with the guest's email); the channel list, Threads (mentions),
     * Activity and search only ever show what the caller may see.
     */
    @Test
    void channelsDirectMessagesAndTheClientConversation() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("PD2_" + UUID.randomUUID()).build());
        // Editor scope: the client conversation is the agency's (ADMIN+), so Minh and An run it as admins; Third stays
        // an editor (USER) and must see none of it.
        User minh = member(agency, ProfileRole.ADMIN, "Minh Le");
        User an = member(agency, ProfileRole.ADMIN, "An Nguyen");
        User third = member(agency, ProfileRole.USER, "Third Person");
        Client brand = client(agency, "Northstar Studio", null);
        Client campaign = client(agency, "September campaign", brand.getId());
        String base = "/api/v1/profiles/" + agency.getId() + "/discussions";

        // A direct message: Minh -> An. A mention of a third teammate is dropped (they can't open a DM).
        mockMvc.perform(post(base + "/channels/dm:" + an.getId() + "/messages").with(csrf()).header("Authorization", auth(minh))
                        .contentType("application/json")
                        .content("{\"body\":\"Quick question about the budget\",\"mentionIds\":[\"" + third.getId() + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mentions.length()").value(0));
        mockMvc.perform(get(base + "/channels/dm:" + minh.getId()).header("Authorization", auth(an)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.channel.kind").value("DIRECT"))
                .andExpect(jsonPath("$.data.channel.title").value("Minh Le"))
                .andExpect(jsonPath("$.data.messages.length()").value(1));
        // Third doesn't see it anywhere: not in channels, activity or search.
        mockMvc.perform(get(base + "/channels").header("Authorization", auth(third)))
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get(base + "/search").param("q", "budget").header("Authorization", auth(third)))
                .andExpect(jsonPath("$.data.items.length()").value(0));
        mockMvc.perform(get(base + "/search").param("q", "BUDGET").header("Authorization", auth(an)))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].channel.key").value("dm:" + minh.getId()));
        mockMvc.perform(get(base + "/channels/dm:" + minh.getId()).header("Authorization", auth(minh)))
                .andExpect(status().isNotFound());

        // The brand's client conversation is admin-only: an editor gets the same 404 as a channel that doesn't exist.
        mockMvc.perform(get(base + "/channels/client:" + brand.getId()).header("Authorization", auth(third)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1393));
        mockMvc.perform(post(base + "/channels/client:" + brand.getId() + "/messages").with(csrf())
                        .header("Authorization", auth(third)).contentType("application/json")
                        .content("{\"body\":\"Can I say hi?\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1393));
        // The brand's client conversation: only on a brand, never a campaign.
        mockMvc.perform(get(base + "/channels/client:" + campaign.getId()).header("Authorization", auth(minh)))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(base + "/channels/client:" + brand.getId() + "/messages").with(csrf())
                        .header("Authorization", auth(minh)).contentType("application/json")
                        .content("{\"body\":\"Hi! First cut is ready.\",\"mentionIds\":[\"" + an.getId() + "\"],"
                                + "\"projectIds\":[" + campaign.getId() + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.projects[0].name").value("September campaign"));

        ClientShareLinkAdminService.CreatedShareLink viewer = linkAdmin.createClientShareLink(brand.getId(), agency.getId(),
                null, new ClientShareLinkAdminService.LinkAccess(false, false, null, null));
        ClientShareLinkAdminService.CreatedShareLink guest = linkAdmin.createClientShareLink(brand.getId(), agency.getId(),
                null, new ClientShareLinkAdminService.LinkAccess(true, false, null, "guest@client.com"));
        String portal = "/api/v1/portal/share/";
        mockMvc.perform(get(portal + viewer.rawToken() + "/conversation").header("X-Forwarded-For", "198.51.100.7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.messages.length()").value(1))
                .andExpect(jsonPath("$.data.messages[0].fromClient").value(false))
                .andExpect(jsonPath("$.data.messages[0].authorName").value("Minh Le"));
        mockMvc.perform(post(portal + viewer.rawToken() + "/conversation").header("X-Forwarded-For", "198.51.100.8")
                        .contentType("application/json").content("{\"body\":\"Looks great\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1387));
        mockMvc.perform(post(portal + guest.rawToken() + "/conversation").header("X-Forwarded-For", "198.51.100.9")
                        .contentType("application/json").content("{\"body\":\"Looks great\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fromClient").value(true));

        // The team sees the client's reply, signed with the guest's email, and it counts as unread for An.
        mockMvc.perform(get(base + "/channels/client:" + brand.getId()).header("Authorization", auth(an)))
                .andExpect(jsonPath("$.data.channel.guestsCanSee").value(true))
                .andExpect(jsonPath("$.data.messages[1].clientAuthor").value("guest@client.com"))
                .andExpect(jsonPath("$.data.messages[1].mine").value(false))
                .andExpect(jsonPath("$.data.unread").value(2));
        mockMvc.perform(get(base + "/channels").header("Authorization", auth(an)))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].key").value("client:" + brand.getId()))
                .andExpect(jsonPath("$.data[0].lastMessagePreview").value("Looks great"));

        // Threads: An was mentioned once (in the client conversation); Activity shows all three messages.
        mockMvc.perform(get(base + "/mentions").header("Authorization", auth(an)))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].channel.kind").value("CLIENT"));
        mockMvc.perform(get(base + "/activity").header("Authorization", auth(an)))
                .andExpect(jsonPath("$.data.items.length()").value(3));
        assertThat(notificationRepository.findAll().stream()
                .filter(n -> third.getId().equals(n.getUserId()))).isEmpty();
        // The editor's channel list still holds nothing of it once the client has replied.
        mockMvc.perform(get(base + "/channels").header("Authorization", auth(third)))
                .andExpect(jsonPath("$.data.length()").value(0));
        // ...nor do their Threads, Activity or search: the client conversation never reaches an editor's feeds.
        mockMvc.perform(get(base + "/activity").header("Authorization", auth(third)))
                .andExpect(jsonPath("$.data.items.length()").value(0))
                .andExpect(jsonPath("$.data.hasMore").value(false));
        mockMvc.perform(get(base + "/search").param("q", "looks great").header("Authorization", auth(third)))
                .andExpect(jsonPath("$.data.items.length()").value(0));
        mockMvc.perform(get(base + "/mentions").header("Authorization", auth(third)))
                .andExpect(jsonPath("$.data.items.length()").value(0));
    }

    /**
     * Editor scope in the feeds: Threads (mentions), Activity and search hold only what an editor's channel list does
     * — Global, their own DMs and their projects' team channels; never a brand's client conversation, never another
     * project's channel. A mention is dropped when the person mentioned can't open the channel. The scope is part of the
     * feed query, so a burst of hidden messages — however long — never hides an older one they may see.
     */
    @Test
    void anEditorsFeedsHoldOnlyTheChannelsTheyMayOpen() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("PD3_" + UUID.randomUUID()).build());
        User boss = member(agency, ProfileRole.ADMIN, "Boss");
        User scoped = member(agency, ProfileRole.USER, "Scoped Editor");
        User newcomer = member(agency, ProfileRole.USER, "New Editor");
        Workspace ws = workspaceRepository.save(Workspace.builder().name("PD3_" + UUID.randomUUID())
                .profileId(agency.getId()).status(WorkspaceStatus.ACTIVE).build());
        Client brand = client(agency, "Northstar", null);
        Client campaign = client(agency, "Launch", brand.getId());
        Client other = client(agency, "Other brand", null);
        // Scoped has a task in the campaign (which opens its brand's team channel); the newcomer has no task at all.
        Task scopedTask = task(ws, campaign, scoped);
        String base = "/api/v1/profiles/" + agency.getId() + "/discussions";

        // The boss mentions both editors in four channels; only someone who may open the channel keeps the mention.
        sendMentioning(base, boss, "client:" + brand.getId(), "Client budget is signed off", scoped, newcomer)
                .andExpect(jsonPath("$.data.mentions.length()").value(0));
        sendMentioning(base, boss, "project:" + brand.getId(), "Budget kickoff for the team", scoped, newcomer)
                .andExpect(jsonPath("$.data.mentions.length()").value(1))
                .andExpect(jsonPath("$.data.mentions[0].userId").value(scoped.getId()));
        sendMentioning(base, boss, "project:" + other.getId(), "Budget for the other brand", scoped, newcomer)
                .andExpect(jsonPath("$.data.mentions.length()").value(0));
        sendMentioning(base, boss, "global", "Budget all-hands", scoped, newcomer)
                .andExpect(jsonPath("$.data.mentions.length()").value(2));
        assertThat(mentionNotices(newcomer)).isEqualTo(1);
        assertThat(mentionNotices(scoped)).isEqualTo(2);

        // The newcomer (no task): Global only — not the client conversation, not either project channel.
        mockMvc.perform(get(base + "/activity").header("Authorization", auth(newcomer)))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].channel.key").value("global"));
        mockMvc.perform(get(base + "/search").param("q", "budget").header("Authorization", auth(newcomer)))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].channel.key").value("global"));
        mockMvc.perform(get(base + "/mentions").header("Authorization", auth(newcomer)))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].channel.key").value("global"));
        // Scoped: Global plus their brand's team channel, newest first.
        mockMvc.perform(get(base + "/activity").header("Authorization", auth(scoped)))
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].channel.key").value("global"))
                .andExpect(jsonPath("$.data.items[1].channel.key").value("project:" + brand.getId()));
        mockMvc.perform(get(base + "/search").param("q", "budget").header("Authorization", auth(scoped)))
                .andExpect(jsonPath("$.data.items.length()").value(2));
        mockMvc.perform(get(base + "/mentions").header("Authorization", auth(scoped)))
                .andExpect(jsonPath("$.data.items.length()").value(2));
        // The boss sees all four.
        mockMvc.perform(get(base + "/activity").header("Authorization", auth(boss)))
                .andExpect(jsonPath("$.data.items.length()").value(4));
        mockMvc.perform(get(base + "/search").param("q", "budget").header("Authorization", auth(boss)))
                .andExpect(jsonPath("$.data.items.length()").value(4));

        // The task is archived: the brand's channel closes, and a mention made while it was open goes with it.
        scopedTask.setIsArchived(true);
        taskRepository.save(scopedTask);
        mockMvc.perform(get(base + "/mentions").header("Authorization", auth(scoped)))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].channel.key").value("global"));
        mockMvc.perform(get(base + "/activity").header("Authorization", auth(scoped)))
                .andExpect(jsonPath("$.data.items.length()").value(1));

        // Far more newer messages the newcomer can't open than any page (or any number of re-reads) holds: the page
        // still reaches Global.
        LocalDateTime now = LocalDateTime.now();
        List<ProjectMessage> hidden = new ArrayList<>();
        for (int i = 1; i <= 400; i++) {
            hidden.add(ProjectMessage.builder().profileId(agency.getId()).clientId(other.getId())
                    .authorId(boss.getId()).body("Budget line " + i).createdAt(now.plusNanos(i * 1_000_000L)).build());
        }
        messageRepository.saveAll(hidden);
        mockMvc.perform(get(base + "/activity").header("Authorization", auth(newcomer)))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].channel.key").value("global"))
                .andExpect(jsonPath("$.data.hasMore").value(false));
        mockMvc.perform(get(base + "/search").param("q", "budget").header("Authorization", auth(newcomer)))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.hasMore").value(false));
        mockMvc.perform(get(base + "/mentions").header("Authorization", auth(newcomer)))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].channel.key").value("global"));
        mockMvc.perform(get(base + "/activity").header("Authorization", auth(boss)))
                .andExpect(jsonPath("$.data.items.length()").value(30))
                .andExpect(jsonPath("$.data.hasMore").value(true));
    }

    /**
     * Editor scope on references: a task or project reference echoes its title, live status or client name to everyone
     * in the channel, so an editor may only reference their own tasks and projects — in Global or a DM as anywhere else
     * — and a reference outside a reader's scope shows to that editor as unavailable, whoever posted it.
     */
    @Test
    void anEditorCanNeitherReferenceNorReadTasksAndProjectsOutsideTheirScope() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("PD4_" + UUID.randomUUID()).build());
        User boss = member(agency, ProfileRole.ADMIN, "Boss");
        User editor = member(agency, ProfileRole.USER, "Editor");
        User newcomer = member(agency, ProfileRole.USER, "New Editor");
        Workspace ws = workspaceRepository.save(Workspace.builder().name("PD4_" + UUID.randomUUID())
                .profileId(agency.getId()).status(WorkspaceStatus.ACTIVE).build());
        Client brand = client(agency, "Northstar", null);
        Client secret = client(agency, "Secret client", null);
        Task editorsTask = task(ws, brand, editor);
        Task othersTask = task(ws, secret, boss);
        String base = "/api/v1/profiles/" + agency.getId() + "/discussions";

        // An editor with no task probes Global with another client's id, then another editor's task: refused, and the
        // same refusal as an id that doesn't exist — nothing is saved, nothing is echoed.
        for (String probe : List.of("\"projectIds\":[" + secret.getId() + "]",
                "\"taskIds\":[\"" + othersTask.getId() + "\"]", "\"taskIds\":[\"" + editorsTask.getId() + "\"]",
                "\"projectIds\":[" + Integer.MAX_VALUE + "]")) {
            mockMvc.perform(post(base + "/channels/global/messages").with(csrf()).header("Authorization", auth(newcomer))
                            .contentType("application/json").content("{\"body\":\"x\"," + probe + "}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(1390));
        }
        // Same in a DM.
        mockMvc.perform(post(base + "/channels/dm:" + boss.getId() + "/messages").with(csrf())
                        .header("Authorization", auth(editor)).contentType("application/json")
                        .content("{\"body\":\"x\",\"taskIds\":[\"" + othersTask.getId() + "\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1390));
        assertThat(messageRepository.findAll().stream().filter(m -> agency.getId().equals(m.getProfileId())))
                .isEmpty();

        // Their own task and project: fine.
        mockMvc.perform(post(base + "/channels/global/messages").with(csrf()).header("Authorization", auth(editor))
                        .contentType("application/json").content("{\"body\":\"Mine\",\"taskIds\":[\""
                                + editorsTask.getId() + "\"],\"projectIds\":[" + brand.getId() + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks[0].title").value(editorsTask.getTitle()))
                .andExpect(jsonPath("$.data.projects[0].name").value("Northstar"));
        // The boss references the secret client's task and the client itself in Global.
        mockMvc.perform(post(base + "/channels/global/messages").with(csrf()).header("Authorization", auth(boss))
                        .contentType("application/json").content("{\"body\":\"Theirs\",\"taskIds\":[\""
                                + othersTask.getId() + "\"],\"projectIds\":[" + secret.getId() + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tasks[0].available").value(true));

        // Reading Global: the boss sees every reference; the editor sees their own, and the boss's as unavailable —
        // no title, no status, no client name. The newcomer sees neither editor's nor the boss's.
        mockMvc.perform(get(base + "/channels/global").header("Authorization", auth(boss)))
                .andExpect(jsonPath("$.data.messages[0].tasks[0].title").value(editorsTask.getTitle()))
                .andExpect(jsonPath("$.data.messages[1].tasks[0].status").value(othersTask.getStatus()))
                .andExpect(jsonPath("$.data.messages[1].projects[0].name").value("Secret client"));
        mockMvc.perform(get(base + "/channels/global").header("Authorization", auth(editor)))
                .andExpect(jsonPath("$.data.messages[0].tasks[0].available").value(true))
                .andExpect(jsonPath("$.data.messages[0].projects[0].available").value(true))
                .andExpect(jsonPath("$.data.messages[1].tasks[0].available").value(false))
                .andExpect(jsonPath("$.data.messages[1].tasks[0].title").doesNotExist())
                .andExpect(jsonPath("$.data.messages[1].tasks[0].status").doesNotExist())
                .andExpect(jsonPath("$.data.messages[1].projects[0].available").value(false))
                .andExpect(jsonPath("$.data.messages[1].projects[0].name").doesNotExist());
        mockMvc.perform(get(base + "/activity").header("Authorization", auth(newcomer)))
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].message.tasks[0].available").value(false))
                .andExpect(jsonPath("$.data.items[0].message.projects[0].name").doesNotExist())
                .andExpect(jsonPath("$.data.items[1].message.tasks[0].title").doesNotExist());
    }

    private org.springframework.test.web.servlet.ResultActions sendMentioning(String base, User author, String channel,
                                                                              String body, User... mentioned)
            throws Exception {
        String ids = java.util.Arrays.stream(mentioned).map(u -> "\"" + u.getId() + "\"")
                .collect(java.util.stream.Collectors.joining(","));
        return mockMvc.perform(post(base + "/channels/" + channel + "/messages").with(csrf())
                        .header("Authorization", auth(author)).contentType("application/json")
                        .content("{\"body\":\"" + body + "\",\"mentionIds\":[" + ids + "]}"))
                .andExpect(status().isOk());
    }

    private long mentionNotices(User user) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()) && n.getType() == NotificationType.DISCUSSION_MENTION)
                .count();
    }
}
