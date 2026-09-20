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
