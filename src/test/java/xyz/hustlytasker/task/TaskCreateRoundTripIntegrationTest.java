package xyz.hustlytasker.task;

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
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskResourceFormat;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * QA VQ-16 (catalogue [ADD-02], [ADD-11]) — the create wizard's fields, round-tripped through the database over HTTP: create a
 * task (single, a batch of one, a batch of two) with a distinct value in EVERY field the wizard has, read it back the way the
 * web app does ({@code GET /tasks/{id}} for the detail, {@code GET /workspaces/{ws}/tasks} for the list), and every value is
 * in its own field — the Manager in {@code managerId}, the links unpacked by the same parser the detail uses, the Delivery
 * fields empty. A batch with a Manager who cannot manage writes nothing; claim, return, assign and unassign never move the
 * Manager; the admin update sets and clears it; nothing picked makes the creator the Manager ([ADD-11] a); a Manager
 * demoted to MEMBER stops getting the manager notices.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskCreateRoundTripIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    JavaMailSender javaMailSender;

    @Autowired private org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;
    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired NotificationRepository notificationRepository;

    // ---------------------------------------------------------------------------------------------------------------
    // Round trip
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void aSingleTaskKeepsEveryWizardField() throws Exception {
        Ws ws = newWorkspace("rt_single", false);
        Map<String, Object> sent = wizardFields(ws, "s1", 1);
        // [ADD-02] b: a Delivery folder sent with the create (an older client) is not stored — assertRoundTrip reads null.
        sent.put("fileLink", "https://delivery.example.com/s1");

        String created = create(ws.admin(), ws, sent)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.managerId").value(ws.manager().getId()))
                .andReturn().getResponse().getContentAsString();

        assertRoundTrip(ws, JsonPath.read(created, "$.data.id"), sent);
    }

    @Test
    void aBatchOfOneKeepsEveryWizardField() throws Exception {
        Ws ws = newWorkspace("rt_batch1", false);
        Map<String, Object> sent = wizardFields(ws, "b1", 2);

        String res = batch(ws.admin(), ws, List.of(sent))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(1))
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(res, "$.data.taskIds");

        assertEquals(1, ids.size());
        assertRoundTrip(ws, ids.get(0), sent);
    }

    @Test
    void aBatchOfTwoKeepsEveryWizardFieldOnEachTask() throws Exception {
        Ws ws = newWorkspace("rt_batch2", false);
        Map<String, Object> first = wizardFields(ws, "b2a", 3);
        Map<String, Object> second = wizardFields(ws, "b2b", 4);

        String res = batch(ws.admin(), ws, List.of(first, second))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(2))
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(res, "$.data.taskIds");

        assertEquals(2, ids.size());
        assertRoundTrip(ws, ids.get(0), first);
        assertRoundTrip(ws, ids.get(1), second);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Who may be picked
    // ---------------------------------------------------------------------------------------------------------------

    /** All-or-nothing: the bad Manager is on the second row, and the first row is not written either. */
    @Test
    void aBatchWithAManagerWhoCannotManageCreatesNoTask() throws Exception {
        Ws ws = newWorkspace("rt_badmgr", false);
        Map<String, Object> good = wizardFields(ws, "ok", 5);
        Map<String, Object> bad = wizardFields(ws, "bad", 6);
        bad.put("managerId", ws.editor().getId()); // a MEMBER — an editor is not a manager

        batch(ws.admin(), ws, List.of(good, bad))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.TASK_MANAGER_INVALID.getCode()));
        assertEquals(0, tasksIn(ws), "no task at all — the valid first row included");

        // Same answer on the single path, and for an admin of ANOTHER workspace.
        Ws other = newWorkspace("rt_badmgr_other", false);
        Map<String, Object> outsider = wizardFields(ws, "outsider", 7);
        outsider.put("managerId", other.admin().getId());
        create(ws.admin(), ws, outsider)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1595));
        assertEquals(0, tasksIn(ws));

        // A locked OWNER is no one's manager.
        User locked = newMember(ws, "rt_locked_owner", WorkspaceRole.OWNER);
        locked.setRole(UserRole.LOCKED);
        userRepository.save(locked);
        Map<String, Object> lockedPick = wizardFields(ws, "locked", 8);
        lockedPick.put("managerId", locked.getId());
        create(ws.admin(), ws, lockedPick)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1595));
        assertEquals(0, tasksIn(ws));
    }

    // ---------------------------------------------------------------------------------------------------------------
    // The Manager is not the assigner
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Claim, return, assign and unassign rewrite or clear {@code assignedById}; none of them touches {@code managerId}. The
     * marketplace notices follow the manager rule: the picked Manager hears about the claim, the other admin does not.
     */
    @Test
    void claimReturnAssignAndUnassignKeepTheManager() throws Exception {
        Ws ws = newWorkspace("rt_keep", true);
        User otherAdmin = newMember(ws, "rt_keep_admin2", WorkspaceRole.ADMIN);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", "Queue clip " + UUID.randomUUID());
        body.put("managerId", ws.manager().getId());
        String taskId = JsonPath.read(create(ws.admin(), ws, body).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.id");
        String manager = ws.manager().getId();

        // The editor claims it from the marketplace: the claim clears assignedById — not the Manager.
        mockMvc.perform(post("/api/v1/tasks/" + taskId + "/claim").with(csrf()).header("Authorization", bearer(ws.editor()))
                        .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.managerId").value(manager));
        Task claimed = reload(taskId);
        assertEquals(manager, claimed.getManagerId());
        assertNull(claimed.getAssignedById());
        Set<String> told = notificationRepository.findAll().stream()
                .filter(n -> NotificationType.TASK_CLAIMED.equals(n.getType()) && taskId.equals(n.getTaskId()))
                .map(Notification::getUserId).collect(Collectors.toSet());
        assertEquals(Set.of(manager), told, "the picked Manager hears about the claim — not every admin");
        assertTrue(!told.contains(otherAdmin.getId()) && !told.contains(ws.admin().getId()));

        // ...returns it.
        mockMvc.perform(post("/api/v1/tasks/" + taskId + "/return").with(csrf()).header("Authorization", bearer(ws.editor()))
                        .contentType("application/json").content("{\"version\":" + claimed.getVersion() + "}"))
                .andExpect(status().isOk());
        Task returned = reload(taskId);
        assertEquals(manager, returned.getManagerId());
        assertNull(returned.getAssigneeId());

        // An admin assigns it: assignedById becomes that admin — the Manager stays who was picked.
        mockMvc.perform(patch("/api/v1/tasks/" + taskId + "/assignee").with(csrf()).header("Authorization", bearer(otherAdmin))
                        .contentType("application/json")
                        .content("{\"assigneeId\":\"" + ws.editor().getId() + "\",\"version\":" + returned.getVersion() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assignedById").value(otherAdmin.getId()))
                .andExpect(jsonPath("$.data.managerId").value(manager));
        Task assigned = reload(taskId);

        // ...and takes it back off.
        mockMvc.perform(delete("/api/v1/tasks/" + taskId + "/assignee").with(csrf()).header("Authorization", bearer(otherAdmin))
                        .param("version", String.valueOf(assigned.getVersion())))
                .andExpect(status().isOk());
        Task unassigned = reload(taskId);
        assertNull(unassigned.getAssignedById());
        assertEquals(manager, unassigned.getManagerId(), "unassign clears the assigner, never the Manager");
    }

    @Test
    void theAdminUpdateSetsKeepsAndClearsTheManager() throws Exception {
        Ws ws = newWorkspace("rt_update", false);
        User otherAdmin = newMember(ws, "rt_update_admin2", WorkspaceRole.ADMIN);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", "Update me " + UUID.randomUUID());
        String taskId = JsonPath.read(create(ws.admin(), ws, body).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.id");
        assertEquals(ws.admin().getId(), reload(taskId).getManagerId(), "no Manager picked = the creator ([ADD-11] a)");

        update(ws.admin(), taskId, "{\"managerId\":\"" + otherAdmin.getId() + "\",\"version\":0}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.managerId").value(otherAdmin.getId()));

        // An editor cannot be the Manager — refused, nothing written.
        update(ws.admin(), taskId, "{\"managerId\":\"" + ws.editor().getId() + "\",\"version\":1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1595));
        assertEquals(1, reload(taskId).getVersion());

        // Absent = keep.
        update(ws.admin(), taskId, "{\"title\":\"Renamed\",\"version\":1}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.managerId").value(otherAdmin.getId()));

        // "" = clear.
        update(ws.admin(), taskId, "{\"managerId\":\"\",\"version\":2}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.managerId").doesNotExist());
        assertNull(reload(taskId).getManagerId());
    }

    // ---------------------------------------------------------------------------------------------------------------
    // [ADD-11] a — nothing picked: the creator manages the task
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * A single task and every batch row created without a Manager are managed by their creator, so the marketplace claim
     * of such a task tells the creator — not every admin.
     */
    @Test
    void withNoManagerPickedTheCreatorIsTheManager() throws Exception {
        Ws ws = newWorkspace("rt_creator", true);
        User otherAdmin = newMember(ws, "rt_creator_admin2", WorkspaceRole.ADMIN);
        Map<String, Object> single = new LinkedHashMap<>();
        single.put("title", "No manager picked " + UUID.randomUUID());
        String taskId = JsonPath.read(create(ws.admin(), ws, single)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.managerId").value(ws.admin().getId()))
                .andReturn().getResponse().getContentAsString(), "$.data.id");

        Map<String, Object> blank = new LinkedHashMap<>();
        blank.put("title", "Blank manager " + UUID.randomUUID());
        blank.put("managerId", "");
        Map<String, Object> absent = new LinkedHashMap<>();
        absent.put("title", "Absent manager " + UUID.randomUUID());
        List<String> ids = JsonPath.read(batch(ws.admin(), ws, List.of(blank, absent))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.taskIds");
        assertEquals(2, ids.size());
        for (String id : ids) {
            assertEquals(ws.admin().getId(), reload(id).getManagerId(), "batch row " + id);
        }

        mockMvc.perform(post("/api/v1/tasks/" + taskId + "/claim").with(csrf()).header("Authorization", bearer(ws.editor()))
                        .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isOk());
        assertEquals(Set.of(ws.admin().getId()), claimNoticesFor(taskId), "the creator manages it — not every admin");
        assertTrue(!claimNoticesFor(taskId).contains(otherAdmin.getId()));
    }

    /**
     * Review finding (VQ-16): a Manager demoted to MEMBER can no longer open the task, so they stop being its manager — the
     * notices fall back (here: no assigner after a claim, so every active OWNER/ADMIN).
     */
    @Test
    void aManagerDemotedToMemberNoLongerGetsTheManagerNotices() throws Exception {
        Ws ws = newWorkspace("rt_demoted", true);
        User otherAdmin = newMember(ws, "rt_demoted_admin2", WorkspaceRole.ADMIN);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", "Demoted manager " + UUID.randomUUID());
        body.put("managerId", ws.manager().getId());
        String taskId = JsonPath.read(create(ws.admin(), ws, body).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.id");

        WorkspaceMember row = workspaceMemberRepository.findByUserIdAndWorkspaceId(ws.manager().getId(), ws.id())
                .orElseThrow();
        row.setRole(WorkspaceRole.MEMBER);
        workspaceMemberRepository.save(row);

        mockMvc.perform(post("/api/v1/tasks/" + taskId + "/claim").with(csrf()).header("Authorization", bearer(ws.editor()))
                        .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.managerId").value(ws.manager().getId()));
        assertEquals(Set.of(ws.admin().getId(), otherAdmin.getId()), claimNoticesFor(taskId),
                "the other admins hear about the claim — not the demoted Manager");
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------------------------

    private Set<String> claimNoticesFor(String taskId) {
        return notificationRepository.findAll().stream()
                .filter(n -> NotificationType.TASK_CLAIMED.equals(n.getType()) && taskId.equals(n.getTaskId()))
                .map(Notification::getUserId).collect(Collectors.toSet());
    }

    /**
     * One value per wizard field, each distinct (and distinct per {@code n}): General (client, Manager, Editor, type, kind,
     * deadline, name), Finance (client price, editor reward, rate), Assets (raw, collect file, B-rolls, references, submission,
     * script, notes).
     */
    private Map<String, Object> wizardFields(Ws ws, String tag, int n) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("title", "Video " + tag + " " + UUID.randomUUID());
        f.put("clientId", ws.client().getId());
        f.put("assigneeId", ws.editor().getId());
        f.put("managerId", ws.manager().getId());
        f.put("deadline", String.format("2026-11-%02dT00:00:00", 10 + n));
        f.put("type", "Type " + tag);
        f.put("kind", "DOCUMENT");
        f.put("jobPriceUSD", new BigDecimal("100." + (10 + n)));
        f.put("wageVND", new BigDecimal(String.valueOf(500_000 + n)));
        f.put("exchangeRate", new BigDecimal(String.valueOf(25_000 + n)));
        f.put("notesEn", "<p>Notes " + tag + "</p>");
        f.put("collectFilesLink", "https://collect.example.com/" + tag);
        Map<String, Object> links = new LinkedHashMap<>();
        links.put("linkRaw", "https://raw.example.com/" + tag);
        links.put("linkBroll", "https://broll.example.com/" + tag);
        links.put("submissionFolder", "https://submit.example.com/" + tag);
        links.put("referenceLink", "https://ref.example.com/" + tag);
        links.put("scriptLink", "https://script.example.com/" + tag);
        f.put("links", links);
        return f;
    }

    @SuppressWarnings("unchecked")
    private void assertRoundTrip(Ws ws, String taskId, Map<String, Object> sent) throws Exception {
        String detail = mockMvc.perform(get("/api/v1/tasks/" + taskId).header("Authorization", bearer(ws.admin())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Map<String, Object> t = JsonPath.read(detail, "$.data");

        assertEquals(sent.get("title"), t.get("title"));
        assertEquals(sent.get("clientId"), t.get("clientId"));
        assertEquals(sent.get("assigneeId"), t.get("assigneeId"));
        assertEquals(sent.get("managerId"), t.get("managerId"), "the picked Manager");
        assertEquals(ws.admin().getId(), t.get("assignedById"), "the assigner is the creator — not the Manager");
        assertEquals(LocalDateTime.parse((String) sent.get("deadline")), LocalDateTime.parse((String) t.get("deadline")));
        assertEquals(sent.get("type"), t.get("type"));
        assertEquals(sent.get("kind"), t.get("kind"));
        assertEquals(TaskStatusCatalog.statusForAssignee((String) sent.get("assigneeId")), t.get("status"));
        assertMoney(sent.get("jobPriceUSD"), t.get("jobPriceUSD"));
        assertMoney(sent.get("wageVND"), t.get("wageVND"));
        assertMoney(sent.get("wageVND"), t.get("value"));
        assertMoney(sent.get("exchangeRate"), t.get("exchangeRate"));
        assertEquals(sent.get("notesEn"), t.get("notesEn"));
        assertEquals(sent.get("collectFilesLink"), t.get("collectFilesLink"));

        // The links, unpacked by the parser the task detail uses (lib/task-resources.ts mirrors TaskResourceFormat).
        Map<String, Object> links = (Map<String, Object>) sent.get("links");
        TaskResourceFormat.ResourceLinks resources = TaskResourceFormat.parseResources((String) t.get("resources"));
        assertEquals(links.get("linkRaw"), resources.linkRaw());
        assertEquals(links.get("linkBroll"), resources.linkBroll());
        assertEquals(links.get("submissionFolder"), resources.submissionFolder(), "the wizard's Submission");
        TaskResourceFormat.ReferenceLinks references = TaskResourceFormat.parseReferences((String) t.get("references"));
        assertEquals(links.get("referenceLink"), references.referenceLink());
        assertEquals(links.get("scriptLink"), references.scriptLink());

        // [ADD-02] (b): the Delivery — the editor's product link and the delivery folder — is empty at creation.
        assertNull(t.get("productLink"), "Delivery link empty");
        assertNull(t.get("fileLink"), "Delivery folder empty");

        // The list row the web app reads carries the Manager and the raw link too.
        String list = mockMvc.perform(get("/api/v1/workspaces/" + ws.id() + "/tasks").param("size", "100")
                        .header("Authorization", bearer(ws.admin())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> managers = JsonPath.read(list, "$.data.content[?(@.id == '" + taskId + "')].managerId");
        assertEquals(List.of((String) sent.get("managerId")), managers);
        List<String> raw = JsonPath.read(list, "$.data.content[?(@.id == '" + taskId + "')].rawFootageUrl");
        assertEquals(List.of((String) links.get("linkRaw")), raw);

        // And the row itself, without the JSON layer.
        Task row = reload(taskId);
        assertEquals(sent.get("managerId"), row.getManagerId());
        assertNull(row.getProductLink());
        assertNull(row.getFileLink());
    }

    private static void assertMoney(Object expected, Object actual) {
        assertEquals(0, new BigDecimal(String.valueOf(expected)).compareTo(new BigDecimal(String.valueOf(actual))),
                "expected " + expected + " but was " + actual);
    }

    record Ws(Profile profile, Workspace workspace, User admin, User manager, User editor, Client client) {
        String id() {
            return workspace.getId();
        }
    }

    private Ws newWorkspace(String tag, boolean marketplaceOpen) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(marketplaceOpen).build());
        User admin = newUser(tag + "_admin");
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, workspace.getId(), admin.getId(), "VIEW_MONEY");
        Ws partial = new Ws(profile, workspace, admin, null, null, null);
        User manager = newMember(partial, tag + "_manager", WorkspaceRole.OWNER);
        User editor = newMember(partial, tag + "_editor", WorkspaceRole.MEMBER);
        Client client = clientRepository.save(Client.builder().name(tag + "_client_" + UUID.randomUUID())
                .profileId(profile.getId()).status("ACTIVE").tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
        return new Ws(profile, workspace, admin, manager, editor, client);
    }

    private User newMember(Ws ws, String tag, WorkspaceRole role) {
        User user = newUser(tag);
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.id()).role(role).build());
        return user;
    }

    private User newUser(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private long tasksIn(Ws ws) {
        return taskRepository.findAll().stream().filter(t -> ws.id().equals(t.getWorkspaceId())).count();
    }

    private Task reload(String taskId) {
        return taskRepository.findById(taskId).orElseThrow();
    }

    private ResultActions create(User caller, Ws ws, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + ws.id() + "/tasks").with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions batch(User caller, Ws ws, List<Map<String, Object>> rows) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("rows", rows);
        body.put("skipInvalid", false);
        return mockMvc.perform(post("/api/v1/workspaces/" + ws.id() + "/tasks/batch").with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions update(User caller, String taskId, String json) throws Exception {
        return mockMvc.perform(patch("/api/v1/tasks/" + taskId).with(csrf())
                .header("Authorization", bearer(caller)).contentType("application/json").content(json));
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
