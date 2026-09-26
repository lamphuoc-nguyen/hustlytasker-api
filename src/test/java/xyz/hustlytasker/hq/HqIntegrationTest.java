package xyz.hustlytasker.hq;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.hq.repository.HqBoardRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Velox HQ against real Postgres (V34): team-only access (a CLIENT-role member and another agency are refused), boards
 * and folders per agency, creator-or-admin edits, unique folder names, and deleting a folder un-filing its boards.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class HqIntegrationTest {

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
    @Autowired private HqBoardRepository boardRepository;
    @Autowired private xyz.hustlytasker.hq.repository.HqItemFileRepository fileRepository;
    @Autowired private xyz.hustlytasker.notification.repository.NotificationRepository notificationRepository;
    @Autowired private xyz.hustlytasker.review.storage.FakeR2Storage fakeR2Storage;

    private User member(Profile profile, ProfileRole role) {
        User user = userRepository.save(User.builder()
                .username("hq_" + UUID.randomUUID()).email("hq" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(user.getId()).profileId(profile.getId()).role(role).build());
        return user;
    }

    private String auth(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private static String idOf(ResultActions result) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.data.id");
    }

    @Test
    void aBoardStartsWithThreeStagesAndTheTeamMovesItemsBetweenThem() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("HQb_" + UUID.randomUUID()).build());
        User owner = member(agency, ProfileRole.USER);
        User colleague = member(agency, ProfileRole.USER);
        User stranger = member(profileRepository.save(Profile.builder().name("HQx_" + UUID.randomUUID()).build()),
                ProfileRole.OWNER);
        String base = "/api/v1/profiles/" + agency.getId() + "/hq";

        String boardId = idOf(mockMvc.perform(post(base + "/boards").with(csrf()).header("Authorization", auth(owner))
                        .contentType("application/json").content("{\"name\":\"Production handbook\"}"))
                .andExpect(status().isOk()));
        String content = mockMvc.perform(get(base + "/boards/" + boardId + "/content").header("Authorization", auth(colleague)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stages.length()").value(3))
                .andExpect(jsonPath("$.data.stages[0].name").value("To do"))
                .andExpect(jsonPath("$.data.stages[2].name").value("Done"))
                .andExpect(jsonPath("$.data.board.itemCount").value(0))
                .andReturn().getResponse().getContentAsString();
        String toDo = com.jayway.jsonpath.JsonPath.read(content, "$.data.stages[0].id");
        String inProgress = com.jayway.jsonpath.JsonPath.read(content, "$.data.stages[1].id");

        // Any teammate adds items — a title is required, so no empty "Untitled" rows pile up.
        mockMvc.perform(post(base + "/boards/" + boardId + "/items").with(csrf()).header("Authorization", auth(colleague))
                        .contentType("application/json").content("{\"stageId\":\"" + toDo + "\",\"title\":\"   \"}"))
                .andExpect(status().isBadRequest());
        String first = idOf(mockMvc.perform(post(base + "/boards/" + boardId + "/items").with(csrf())
                        .header("Authorization", auth(colleague)).contentType("application/json")
                        .content("{\"stageId\":\"" + toDo + "\",\"title\":\"Editing quality checklist\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sortOrder").value(0)));
        String second = idOf(mockMvc.perform(post(base + "/boards/" + boardId + "/items").with(csrf())
                        .header("Authorization", auth(colleague)).contentType("application/json")
                        .content("{\"stageId\":\"" + toDo + "\",\"title\":\"Client handoff SOP\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sortOrder").value(1)));

        // Only a teammate can be the assignee.
        mockMvc.perform(patch(base + "/items/" + first).with(csrf()).header("Authorization", auth(owner))
                        .contentType("application/json").content("{\"assigneeId\":\"" + stranger.getId() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1377));
        mockMvc.perform(patch(base + "/items/" + first).with(csrf()).header("Authorization", auth(owner))
                        .contentType("application/json").content("{\"assigneeId\":\"" + owner.getId() + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assignee.id").value(owner.getId()));

        // Drag the second card to the top of "In progress"; the stage it left closes its gap.
        mockMvc.perform(post(base + "/items/" + second + "/move").with(csrf()).header("Authorization", auth(owner))
                        .contentType("application/json").content("{\"stageId\":\"" + inProgress + "\",\"position\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stageId").value(inProgress))
                .andExpect(jsonPath("$.data.sortOrder").value(0));
        mockMvc.perform(get(base + "/boards/" + boardId + "/content").header("Authorization", auth(owner)))
                .andExpect(jsonPath("$.data.board.itemCount").value(2))
                .andExpect(jsonPath("$.data.items[?(@.id == '" + first + "')].sortOrder").value(org.hamcrest.Matchers.contains(0)));

        // Deleting a stage moves its items next door; the last stage can't go.
        mockMvc.perform(delete(base + "/stages/" + inProgress).with(csrf()).header("Authorization", auth(owner)))
                .andExpect(status().isOk());
        String afterDelete = mockMvc.perform(get(base + "/boards/" + boardId + "/content").header("Authorization", auth(owner)))
                .andExpect(jsonPath("$.data.stages.length()").value(2))
                .andExpect(jsonPath("$.data.board.itemCount").value(2))
                .andReturn().getResponse().getContentAsString();
        java.util.List<String> stayed = com.jayway.jsonpath.JsonPath.read(
                afterDelete, "$.data.items[?(@.id == '" + second + "')].stageId");
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of(toDo), stayed);
        mockMvc.perform(delete(base + "/stages/" + toDo).with(csrf()).header("Authorization", auth(owner)))
                .andExpect(status().isOk());
        String onlyStage = com.jayway.jsonpath.JsonPath.read(
                mockMvc.perform(get(base + "/boards/" + boardId + "/content").header("Authorization", auth(owner)))
                        .andReturn().getResponse().getContentAsString(),
                "$.data.stages[0].id");
        mockMvc.perform(delete(base + "/stages/" + onlyStage).with(csrf()).header("Authorization", auth(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1376));

        // Another teammate may edit a card (shared work) but not delete someone else's.
        mockMvc.perform(patch(base + "/items/" + first).with(csrf()).header("Authorization", auth(owner))
                        .contentType("application/json").content("{\"title\":\"Editing checklist v2\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(delete(base + "/items/" + first).with(csrf()).header("Authorization", auth(owner)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1372));
        mockMvc.perform(delete(base + "/items/" + first).with(csrf()).header("Authorization", auth(colleague)))
                .andExpect(status().isOk());
    }

    /**
     * VX-R13 — the create screen's starting points are column names and nothing else. A list of blanks must not be able
     * to make a board with no columns, since the board would then have nothing to add an item to.
     */
    @Test
    void aNewBoardTakesItsOwnColumnNamesAndFallsBackToTheDefaultThree() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("HQs_" + UUID.randomUUID()).build());
        User owner = member(agency, ProfileRole.USER);
        String base = "/api/v1/profiles/" + agency.getId() + "/hq";

        String chosen = idOf(mockMvc.perform(post(base + "/boards").with(csrf()).header("Authorization", auth(owner))
                        .contentType("application/json")
                        .content("{\"name\":\"Handbook\",\"stages\":[\"Draft\",\" In review \",\"Published\",\"Draft\"]}"))
                .andExpect(status().isOk()));
        mockMvc.perform(get(base + "/boards/" + chosen + "/content").header("Authorization", auth(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stages.length()").value(3))
                .andExpect(jsonPath("$.data.stages[0].name").value("Draft"))
                .andExpect(jsonPath("$.data.stages[1].name").value("In review"))
                .andExpect(jsonPath("$.data.stages[2].name").value("Published"));

        String blanks = idOf(mockMvc.perform(post(base + "/boards").with(csrf()).header("Authorization", auth(owner))
                        .contentType("application/json").content("{\"name\":\"Empty list\",\"stages\":[\"\",\"   \"]}"))
                .andExpect(status().isOk()));
        mockMvc.perform(get(base + "/boards/" + blanks + "/content").header("Authorization", auth(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stages.length()").value(3))
                .andExpect(jsonPath("$.data.stages[0].name").value("To do"));
    }

    @Test
    void theItemPageSavesTheDocumentSafelyAndOnlyNotifyTeamTellsAnyone() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("HQi_" + UUID.randomUUID()).build());
        User author = member(agency, ProfileRole.USER);
        User assignee = member(agency, ProfileRole.USER);
        User outsider = member(profileRepository.save(Profile.builder().name("HQo_" + UUID.randomUUID()).build()),
                ProfileRole.OWNER);
        String base = "/api/v1/profiles/" + agency.getId() + "/hq";
        String boardId = idOf(mockMvc.perform(post(base + "/boards").with(csrf()).header("Authorization", auth(author))
                .contentType("application/json").content("{\"name\":\"Production handbook\"}")));
        String stageId = com.jayway.jsonpath.JsonPath.read(mockMvc.perform(get(base + "/boards/" + boardId + "/content")
                .header("Authorization", auth(author))).andReturn().getResponse().getContentAsString(), "$.data.stages[0].id");
        String itemId = idOf(mockMvc.perform(post(base + "/boards/" + boardId + "/items").with(csrf())
                .header("Authorization", auth(author)).contentType("application/json")
                .content("{\"stageId\":\"" + stageId + "\",\"title\":\"Editing quality checklist\"}")));

        // Details: assignee, due date and a custom field — each one a line of history.
        mockMvc.perform(patch(base + "/items/" + itemId).with(csrf()).header("Authorization", auth(author))
                        .contentType("application/json")
                        .content("{\"assigneeId\":\"" + assignee.getId() + "\",\"dueDate\":\"2026-09-22\","
                                + "\"fields\":[{\"label\":\"Owner team\",\"value\":\"Post\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dueDate").value("2026-09-22"))
                .andExpect(jsonPath("$.data.fields[0].label").value("Owner team"));

        // Autosave with compare-and-set: the second save on the same base version is refused, not merged.
        mockMvc.perform(put(base + "/items/" + itemId + "/document").with(csrf()).header("Authorization", auth(author))
                        .contentType("application/json").content("{\"html\":\"<h2>Before sending</h2>\",\"baseVersion\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.documentVersion").value(1))
                .andExpect(jsonPath("$.data.unannounced").value(true));
        mockMvc.perform(put(base + "/items/" + itemId + "/document").with(csrf()).header("Authorization", auth(assignee))
                        .contentType("application/json").content("{\"html\":\"<p>mine</p>\",\"baseVersion\":0}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1378));

        // Saving told nobody; Notify team tells the assignee (not the announcer), then there's nothing left to announce.
        assertTrue(notificationsFor(assignee).isEmpty());
        mockMvc.perform(post(base + "/items/" + itemId + "/announce").with(csrf()).header("Authorization", auth(author)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.notified").value(1));
        org.junit.jupiter.api.Assertions.assertEquals(1, notificationsFor(assignee).size());
        // The bell links straight to the item.
        String listed = mockMvc.perform(get("/api/v1/notifications").header("Authorization", auth(assignee)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(listed.contains("/dashboard/hq/" + boardId + "/items/" + itemId), listed);
        assertTrue(notificationsFor(author).isEmpty());
        mockMvc.perform(post(base + "/items/" + itemId + "/announce").with(csrf()).header("Authorization", auth(author)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1379));
        mockMvc.perform(get(base + "/items/" + itemId).header("Authorization", auth(assignee)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.document").value("<h2>Before sending</h2>"))
                .andExpect(jsonPath("$.data.unannounced").value(false))
                .andExpect(jsonPath("$.data.board.name").value("Production handbook"))
                .andExpect(jsonPath("$.data.stages.length()").value(3));

        // Comments: anyone on the team; deleting is the author's.
        String commentId = idOf(mockMvc.perform(post(base + "/items/" + itemId + "/comments").with(csrf())
                        .header("Authorization", auth(assignee)).contentType("application/json")
                        .content("{\"body\":\"Checked captions\"}"))
                .andExpect(status().isOk()));
        mockMvc.perform(delete(base + "/comments/" + commentId).with(csrf()).header("Authorization", auth(author)))
                .andExpect(jsonPath("$.code").value(1372));

        // Files: a ticket, the upload, then complete lists it with its real size.
        String fileId = com.jayway.jsonpath.JsonPath.read(mockMvc.perform(post(base + "/items/" + itemId + "/files")
                        .with(csrf()).header("Authorization", auth(author)).contentType("application/json")
                        .content("{\"fileName\":\"brand/fonts.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.uploadUrl").isNotEmpty())
                .andReturn().getResponse().getContentAsString(), "$.data.fileId");
        mockMvc.perform(post(base + "/files/" + fileId + "/complete").with(csrf()).header("Authorization", auth(author)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1383));
        String key = fileRepository.findById(fileId).orElseThrow().getR2Key();
        assertTrue(key.startsWith("hq/" + agency.getId() + "/" + itemId + "/") && key.endsWith("brand_fonts.pdf"));
        fakeR2Storage.putForTest(key, "0123456789ab", "application/pdf");
        mockMvc.perform(post(base + "/files/" + fileId + "/complete").with(csrf()).header("Authorization", auth(author)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sizeBytes").value(12));
        mockMvc.perform(get(base + "/items/" + itemId + "/files").header("Authorization", auth(assignee)))
                .andExpect(jsonPath("$.data[0].fileName").value("brand/fonts.pdf"));
        // VX-E20 — the board's Files tab lists it with its item; another agency gets nothing.
        mockMvc.perform(get(base + "/boards/" + boardId + "/files").header("Authorization", auth(assignee)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].file.fileName").value("brand/fonts.pdf"))
                .andExpect(jsonPath("$.data[0].itemId").value(itemId))
                .andExpect(jsonPath("$.data[0].itemTitle").value("Editing quality checklist"));
        mockMvc.perform(get(base + "/boards/" + boardId + "/files").header("Authorization", auth(outsider)))
                .andExpect(status().is4xxClientError());

        mockMvc.perform(get(base + "/items/" + itemId + "/history").header("Authorization", auth(assignee)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].kind").value("FILE_ADDED"))
                .andExpect(jsonPath("$.data[?(@.kind == 'ANNOUNCED')]").isNotEmpty())
                .andExpect(jsonPath("$.data[?(@.kind == 'DOCUMENT_EDITED')]").isNotEmpty())
                .andExpect(jsonPath("$.data[?(@.kind == 'ASSIGNED')]").isNotEmpty())
                .andExpect(jsonPath("$.data[?(@.kind == 'CREATED')]").isNotEmpty());

        // Another agency sees none of it.
        mockMvc.perform(get(base + "/items/" + itemId).header("Authorization", auth(outsider)))
                .andExpect(status().is4xxClientError());
    }

    private java.util.List<xyz.hustlytasker.notification.entity.Notification> notificationsFor(User user) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()))
                .filter(n -> n.getType() == xyz.hustlytasker.notification.entity.NotificationType.HQ_ITEM_UPDATED)
                .toList();
    }

    /**
     * VX-R14 — a members-only board. The rule has to hold on every road into it, not just the board page: the HQ list,
     * the board's contents, its items and its files all answer the same way, and the agency's admins are never locked
     * out (which is exactly what the screen promises).
     */
    @Test
    void aMembersOnlyBoardIsInvisibleToTheRestOfTheTeamButNeverToAnAgencyAdmin() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("HQm_" + UUID.randomUUID()).build());
        User creator = member(agency, ProfileRole.USER);
        User outsider = member(agency, ProfileRole.USER);
        User invited = member(agency, ProfileRole.USER);
        User admin = member(agency, ProfileRole.ADMIN);
        String base = "/api/v1/profiles/" + agency.getId() + "/hq";

        String boardId = idOf(mockMvc.perform(post(base + "/boards").with(csrf()).header("Authorization", auth(creator))
                        .contentType("application/json").content("{\"name\":\"Pay review\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.visibility").value("TEAM")));
        String stageId = com.jayway.jsonpath.JsonPath.read(
                mockMvc.perform(get(base + "/boards/" + boardId + "/content").header("Authorization", auth(creator)))
                        .andReturn().getResponse().getContentAsString(),
                "$.data.stages[0].id");
        String itemId = idOf(mockMvc.perform(post(base + "/boards/" + boardId + "/items").with(csrf())
                        .header("Authorization", auth(creator)).contentType("application/json")
                        .content("{\"stageId\":\"" + stageId + "\",\"title\":\"Bands\"}"))
                .andExpect(status().isOk()));

        // While it's a team board, everyone on the team sees it.
        mockMvc.perform(get(base).header("Authorization", auth(outsider)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.boards[?(@.id == '" + boardId + "')]").isNotEmpty());

        mockMvc.perform(put(base + "/boards/" + boardId + "/access").with(csrf())
                        .header("Authorization", auth(creator)).contentType("application/json")
                        .content("{\"visibility\":\"MEMBERS\",\"memberIds\":[\"" + invited.getId() + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.visibility").value("MEMBERS"))
                .andExpect(jsonPath("$.data.members.length()").value(1))
                // The admin exception the screen states, as data: the people who can open it whatever the list says.
                .andExpect(jsonPath("$.data.alwaysAllowed[?(@.id == '" + admin.getId() + "')]").isNotEmpty())
                .andExpect(jsonPath("$.data.alwaysAllowed[?(@.id == '" + creator.getId() + "')]").isNotEmpty());

        // Every road in, for someone left off the list.
        mockMvc.perform(get(base).header("Authorization", auth(outsider)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.boards[?(@.id == '" + boardId + "')]").isEmpty());
        for (String path : java.util.List.of("/boards/" + boardId, "/boards/" + boardId + "/content",
                "/boards/" + boardId + "/files", "/boards/" + boardId + "/access", "/items/" + itemId)) {
            mockMvc.perform(get(base + path).header("Authorization", auth(outsider)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(1405));
        }
        mockMvc.perform(post(base + "/boards/" + boardId + "/items").with(csrf())
                        .header("Authorization", auth(outsider))
                        .contentType("application/json")
                        .content("{\"stageId\":\"" + stageId + "\",\"title\":\"Sneaking in\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1405));

        // The named member, and the agency's admin, both open it.
        mockMvc.perform(get(base + "/boards/" + boardId + "/content").header("Authorization", auth(invited)))
                .andExpect(status().isOk());
        mockMvc.perform(get(base + "/boards/" + boardId + "/content").header("Authorization", auth(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.board.memberCount").value(1));

        // Back to the whole team, and the board is everyone's again.
        mockMvc.perform(put(base + "/boards/" + boardId + "/access").with(csrf())
                        .header("Authorization", auth(creator)).contentType("application/json")
                        .content("{\"visibility\":\"TEAM\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.members.length()").value(0));
        mockMvc.perform(get(base + "/boards/" + boardId + "/content").header("Authorization", auth(outsider)))
                .andExpect(status().isOk());
    }

    @Test
    void theTeamBuildsHqWhileClientsAndOtherAgenciesAreKeptOut() throws Exception {
        Profile agency = profileRepository.save(Profile.builder().name("HQ_" + UUID.randomUUID()).build());
        Profile otherAgency = profileRepository.save(Profile.builder().name("HQ_other_" + UUID.randomUUID()).build());
        User editor = member(agency, ProfileRole.USER);
        User colleague = member(agency, ProfileRole.USER);
        User admin = member(agency, ProfileRole.ADMIN);
        User client = member(agency, ProfileRole.CLIENT);
        User outsider = member(otherAgency, ProfileRole.OWNER);
        String base = "/api/v1/profiles/" + agency.getId() + "/hq";

        String folderId = idOf(mockMvc.perform(post(base + "/folders").with(csrf()).header("Authorization", auth(editor))
                        .contentType("application/json").content("{\"name\":\" Playbooks \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Playbooks")));
        mockMvc.perform(post(base + "/folders").with(csrf()).header("Authorization", auth(colleague))
                        .contentType("application/json").content("{\"name\":\"playbooks\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1370));

        String boardId = idOf(mockMvc.perform(post(base + "/boards").with(csrf()).header("Authorization", auth(editor))
                        .contentType("application/json")
                        .content("{\"name\":\"Client onboarding\",\"description\":\"Team playbooks\",\"folderId\":\"" + folderId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.folderId").value(folderId))
                .andExpect(jsonPath("$.data.createdBy.id").value(editor.getId()))
                .andExpect(jsonPath("$.data.canEdit").value(true)));

        mockMvc.perform(get(base).header("Authorization", auth(colleague)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.boards[0].id").value(boardId))
                .andExpect(jsonPath("$.data.boards[0].canEdit").value(false))
                .andExpect(jsonPath("$.data.folders[0].boardCount").value(1));

        // Team only: a client-role member and another agency get nothing — not even whether the board exists.
        mockMvc.perform(get(base).header("Authorization", auth(client))).andExpect(status().is4xxClientError());
        mockMvc.perform(get(base + "/boards/" + boardId).header("Authorization", auth(outsider)))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(get("/api/v1/profiles/" + otherAgency.getId() + "/hq/boards/" + boardId)
                        .header("Authorization", auth(outsider)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1368));

        // Another team member can read but not change someone else's board; an admin can.
        mockMvc.perform(patch(base + "/boards/" + boardId).with(csrf()).header("Authorization", auth(colleague))
                        .contentType("application/json").content("{\"name\":\"Mine now\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1372));
        mockMvc.perform(patch(base + "/boards/" + boardId).with(csrf()).header("Authorization", auth(admin))
                        .contentType("application/json").content("{\"description\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Client onboarding"))
                .andExpect(jsonPath("$.data.description").doesNotExist());

        // Deleting the folder un-files the board; it isn't deleted.
        mockMvc.perform(delete(base + "/folders/" + folderId).with(csrf()).header("Authorization", auth(editor)))
                .andExpect(status().isOk());
        assertTrue(boardRepository.findById(boardId).isPresent());
        assertNull(boardRepository.findById(boardId).orElseThrow().getFolderId());

        mockMvc.perform(delete(base + "/boards/" + boardId).with(csrf()).header("Authorization", auth(colleague)))
                .andExpect(jsonPath("$.code").value(1372));
        mockMvc.perform(delete(base + "/boards/" + boardId).with(csrf()).header("Authorization", auth(editor)))
                .andExpect(status().isOk());
        assertTrue(boardRepository.findById(boardId).isEmpty());
    }
}
