package xyz.hustlytasker.task;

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
import xyz.hustlytasker.task.entity.TagCategory;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TagCategoryRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskTagRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * P8 Giai đoạn E — thư viện tag ({@code TagCategory}) + gán tag cho task ({@code TaskTag}).
 *
 * <h2>⚠️ File này gánh nhiều hơn bình thường</h2>
 * {@code TaskTag} nằm NGOÀI tầm {@code WorkspaceScopedRepositoryTest} ({@code P8-6}/{@code N16}) vì
 * nó không có trục tenant nào. Với mọi bảng khác, một query rò dữ liệu xuyên workspace bị lá chắn đó
 * bắt; ở đây <b>không có gì bắt hộ</b>, nên các test IDOR dưới đây là lớp bảo vệ duy nhất.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskTableEditingIntegrationTest {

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
    @Autowired private TagCategoryRepository tagCategoryRepository;
    @Autowired private TaskTagRepository taskTagRepository;
    @Autowired private TaskRepository taskRepository;

    private User newUser(String prefix) {
        return userRepository.save(User.builder()
                .username(prefix + "_" + UUID.randomUUID())
                .email(prefix + "_" + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    /** Workspace gắn vào một Profile — bắt buộc, vì `TagCategory.profileId` NOT NULL lấy từ đây. */
    private Workspace newWorkspace(User owner, WorkspaceRole role) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("W_" + UUID.randomUUID()).profileId(profile.getId()).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(owner.getId()).workspaceId(ws.getId()).role(role).build());
        return ws;
    }

    private void addMember(Workspace ws, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.getId()).role(role).build());
    }

    private Task newTask(Workspace ws) {
        return taskRepository.save(Task.builder()
                .title("T_" + UUID.randomUUID()).workspaceId(ws.getId())
                .status(TaskStatusCatalog.ASSIGNED)
                .isArchived(false).version(0).build());
    }

    private String createTag(Workspace ws, User caller, String name) throws Exception {
        String body = mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/tags")
                        .with(csrf()).header("Authorization", bearerFor(caller))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return body.replaceAll(".*\"id\"\\s*:\\s*\"([^\"]+)\".*", "$1");
    }

    /** Tạo tag thẳng vào DB — dùng khi cần nhiều tag mà không muốn đi qua trần/guard. */
    private TagCategory seedTag(Workspace ws, User owner, String name) {
        return tagCategoryRepository.save(TagCategory.builder()
                .name(name).userId(owner.getId())
                .profileId(ws.getProfileId()).workspaceId(ws.getId()).build());
    }


    @Autowired private xyz.hustlytasker.task.service.TaskService taskService;
    @Autowired private xyz.hustlytasker.task.resource.TaskResourceService resources;
    @MockitoBean private xyz.hustlytasker.common.fx.FxRateService fx;

    @Test void currencyOnlyHttpPatchPreservesEachTasksOwnAmounts() throws Exception {
        User owner=newUser("table_price"); Workspace ws=newWorkspace(owner,WorkspaceRole.OWNER);
        org.mockito.Mockito.when(fx.current()).thenReturn(new xyz.hustlytasker.common.fx.FxRates(java.util.Map.of(
            xyz.hustlytasker.common.fx.BillingCurrency.USD,new java.math.BigDecimal("26000"),
            xyz.hustlytasker.common.fx.BillingCurrency.EUR,new java.math.BigDecimal("28000")),java.time.Instant.now(),false));
        for(int n=1;n<=4;n++) {
            Task t=newTask(ws); t.setClientCurrency("USD");t.setClientPrice(new java.math.BigDecimal(n+".50"));
            t.setJobPriceUSD(t.getClientPrice());t.setExchangeRate(new java.math.BigDecimal("25000"));
            t.setEditorCurrency("VND");t.setEditorAmount(new java.math.BigDecimal(n*100000));t.setWageVND(t.getEditorAmount());t.setValue(t.getEditorAmount());
            t.setNotesEn("Keep my notes");t=taskRepository.save(t);
            mockMvc.perform(patch("/api/v1/tasks/"+t.getId()+"/pricing").with(csrf()).header("Authorization",bearerFor(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"clientCurrency\":\"EUR\",\"version\":"+t.getVersion()+"}"))
                .andExpect(status().isOk());
            Task after=taskRepository.findById(t.getId()).orElseThrow();
            assertEquals("EUR",after.getClientCurrency()); assertEquals(0,t.getClientPrice().compareTo(after.getClientPrice()));
            assertEquals("VND",after.getEditorCurrency()); assertEquals(0,t.getEditorAmount().compareTo(after.getEditorAmount()));
            assertEquals("Keep my notes",after.getNotesEn());
        }
    }
    @Test void pricingStillRequiresVersionAndRejectsNegativeAmounts() throws Exception {
        User owner=newUser("table_validate"); Workspace ws=newWorkspace(owner,WorkspaceRole.OWNER);Task t=newTask(ws);
        for(String body:java.util.List.of("{\"clientCurrency\":\"EUR\"}","{\"clientPrice\":-1,\"version\":0}"))
            mockMvc.perform(patch("/api/v1/tasks/"+t.getId()+"/pricing").with(csrf()).header("Authorization",bearerFor(owner))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        assertEquals(t.getVersion(),taskRepository.findById(t.getId()).orElseThrow().getVersion());
    }
    @Test void tagTogglePreservesOtherPeoplesTagsAndIsIdempotent() throws Exception {
        User owner=newUser("table_tags"),other=newUser("table_other"); Workspace ws=newWorkspace(owner,WorkspaceRole.OWNER);addMember(ws,other,WorkspaceRole.ADMIN);
        Task t=newTask(ws);var mine=seedTag(ws,owner,"Mine");var theirs=seedTag(ws,other,"Theirs");
        taskTagRepository.save(xyz.hustlytasker.task.entity.TaskTag.builder().taskId(t.getId()).tagCategoryId(theirs.getId()).build());
        String path="/api/v1/tasks/"+t.getId()+"/tags/"+mine.getId();
        for(int n=0;n<2;n++) mockMvc.perform(patch(path).with(csrf()).header("Authorization",bearerFor(owner))
            .contentType(MediaType.APPLICATION_JSON).content("{\"present\":true}")).andExpect(status().isOk());
        assertEquals(2,taskTagRepository.findByTaskId(t.getId()).size());
        mockMvc.perform(patch(path).with(csrf()).header("Authorization",bearerFor(owner)).contentType(MediaType.APPLICATION_JSON).content("{\"present\":false}")).andExpect(status().isOk());
        assertEquals(java.util.List.of(theirs.getId()),taskTagRepository.findByTaskId(t.getId()).stream().map(xyz.hustlytasker.task.entity.TaskTag::getTagCategoryId).toList());
        mockMvc.perform(patch("/api/v1/tasks/"+t.getId()+"/tags/"+theirs.getId()).with(csrf()).header("Authorization",bearerFor(owner))
            .contentType(MediaType.APPLICATION_JSON).content("{\"present\":false}")).andExpect(status().is4xxClientError());
        assertEquals(1,taskTagRepository.findByTaskId(t.getId()).size());
    }
    @Test void tagToggleRejectsForeignTaskForeignTagAndEditor() throws Exception {
        User owner=newUser("table_idor"),stranger=newUser("table_stranger"),editor=newUser("table_editor");
        Workspace ws=newWorkspace(owner,WorkspaceRole.OWNER),foreign=newWorkspace(stranger,WorkspaceRole.OWNER);addMember(ws,editor,WorkspaceRole.MEMBER);
        Task local=newTask(ws),other=newTask(foreign);var mine=seedTag(ws,owner,"Mine");var alien=seedTag(foreign,stranger,"Alien");
        for(String path:java.util.List.of("/api/v1/tasks/"+other.getId()+"/tags/"+mine.getId(),"/api/v1/tasks/"+local.getId()+"/tags/"+alien.getId()))
            mockMvc.perform(patch(path).with(csrf()).header("Authorization",bearerFor(owner)).contentType(MediaType.APPLICATION_JSON).content("{\"present\":true}")).andExpect(status().is4xxClientError());
        mockMvc.perform(patch("/api/v1/tasks/"+local.getId()+"/tags/"+mine.getId()).with(csrf()).header("Authorization",bearerFor(editor))
            .contentType(MediaType.APPLICATION_JSON).content("{\"present\":true}")).andExpect(status().is4xxClientError());
        assertTrue(taskTagRepository.findByTaskId(local.getId()).isEmpty());assertTrue(taskTagRepository.findByTaskId(other.getId()).isEmpty());
    }
    @Test void taskListCarriesNotesTagsAndAuthorizedResources() throws Exception {
        User owner=newUser("table_list"); Workspace ws=newWorkspace(owner,WorkspaceRole.OWNER);Task t=newTask(ws);
        t.setNotesEn("<p>Keep this instruction</p>");t.setFileLink("https://example.com/delivery");taskRepository.save(t);
        var tag=seedTag(ws,owner,"Table tag");taskTagRepository.save(xyz.hustlytasker.task.entity.TaskTag.builder().taskId(t.getId()).tagCategoryId(tag.getId()).build());
        resources.add(owner.getId(),t.getId(),new xyz.hustlytasker.task.resource.TaskResourceService.Input("BROLLS","URL","https://example.com/broll",null,null,null,"Existing b-roll"));
        mockMvc.perform(get("/api/v1/workspaces/"+ws.getId()+"/tasks").header("Authorization",bearerFor(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].notesEn").value("<p>Keep this instruction</p>"))
            .andExpect(jsonPath("$.data.content[0].fileLink").value("https://example.com/delivery"))
            .andExpect(jsonPath("$.data.content[0].tags[0].name").value("Table tag"))
            .andExpect(jsonPath("$.data.content[0].resourceItems[0].slot").value("BROLLS"));
    }
}
