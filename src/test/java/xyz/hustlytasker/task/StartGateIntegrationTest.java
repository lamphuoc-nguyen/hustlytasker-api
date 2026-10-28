package xyz.hustlytasker.task;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.mcp.entity.McpAccessToken;
import xyz.hustlytasker.mcp.entity.McpTokenScope;
import xyz.hustlytasker.mcp.repository.McpAccessTokenRepository;
import xyz.hustlytasker.mcp.util.McpTokens;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.support.AbstractMcpIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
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
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Start gate (V102, QA BUG-START-001, QA-OUTPUT/start-gate/CONTRACT.md) end to end on Postgres: the switch
 * {@code requireStartToView}, who is gated (the task's assigned editor, not started, no management access), the locked
 * payload of every task read (REST and MCP), 403 / 1550 on every content endpoint of the task, and the Start that opens it
 * (once, recorded, idempotent on a repeat).
 */
class StartGateIntegrationTest extends AbstractMcpIntegrationTest {

    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 12, 31, 18, 0);
    private static final String SECRET = "SECRET-brief";
    private static final int START_REQUIRED = 1550;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository historyRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private McpAccessTokenRepository tokenRepository;
    @Autowired private xyz.hustlytasker.portal.repository.TaskCommentRepository commentRepository;

    private record Scene(Profile profile, Workspace workspace, User owner, User admin, User editor, User other, Task task,
                         Task document, ReviewAsset asset, ReviewVersion version) {
    }

    // ======================================================================================================== switch off

    @Test
    void switchOff_theEditorSeesTheirUnstartedTaskAsToday() throws Exception {
        Scene s = scene();

        Map<String, Object> task = data(getOk(s.editor(), "/api/v1/tasks/" + s.task().getId()));
        assertEquals(Boolean.FALSE, task.get("contentLocked"));
        assertEquals(SECRET, task.get("notesEn"));
        assertEquals(1, ((List<?>) task.get("resourceItems")).size());
        assertNotNull(task.get("wageVND"), "their own pay, as today");

        getOk(s.editor(), "/api/v1/tasks/" + s.task().getId() + "/resources");
        getOk(s.editor(), "/api/v1/tasks/" + s.task().getId() + "/comments");
        getOk(s.editor(), "/api/v1/tasks/" + s.task().getId() + "/client-notes");
        getOk(s.editor(), "/api/v1/tasks/" + s.document().getId() + "/document");
        getOk(s.editor(), "/api/v1/review/versions/" + s.version().getId() + "/comments");
        // Another editor: exactly today's answer — the task does not exist for them.
        mockMvc.perform(get("/api/v1/tasks/" + s.task().getId()).header("Authorization", bearer(s.other())))
                .andExpect(status().isNotFound());
    }

    // ===================================================================================================== switch on

    @Test
    void switchOn_theAssignedEditorBeforeStartGetsNoContent_onEveryReadAndEveryContentEndpoint() throws Exception {
        Scene s = scene();
        settings(s, true);
        String id = s.task().getId();

        // GET /tasks/{id}: identity, status, people, dates, version — nothing else.
        Map<String, Object> task = data(getOk(s.editor(), "/api/v1/tasks/" + id));
        assertLocked(task, s);

        // The list (board, list view, Details of a row, the Global list read it) — the row is locked the same way.
        Map<String, Object> row = row(getOk(s.editor(), "/api/v1/workspaces/" + s.workspace().getId() + "/tasks"), id);
        assertLocked(row, s);
        assertTrue(((List<?>) row.get("tags")).isEmpty());
        assertNull(row.get("rawFootageUrl"));

        // Calendar: the entry is flagged.
        String calendar = getOk(s.editor(), "/api/v1/workspaces/" + s.workspace().getId() + "/calendar/tasks");
        List<Boolean> flags = JsonPath.read(calendar, "$.data.items[?(@.id == '" + id + "')].contentLocked");
        assertEquals(List.of(true), flags);

        // Media summary of the task list: nothing for the locked task.
        String summary = getOk(s.editor(), "/api/v1/workspaces/" + s.workspace().getId() + "/tasks/media-summary?taskIds=" + id);
        assertEquals(0, ((List<?>) JsonPath.read(summary, "$.data")).size());

        // Every content endpoint of the task: 403 / 1550.
        for (String path : List.of(
                "/api/v1/tasks/" + id + "/resources",
                "/api/v1/tasks/" + id + "/comments",
                "/api/v1/tasks/" + id + "/client-notes",
                "/api/v1/tasks/" + id + "/project-files",
                "/api/v1/tasks/" + id + "/tags",
                "/api/v1/tasks/" + id + "/review-asset",
                "/api/v1/review/assets/" + s.asset().getId() + "/versions",
                "/api/v1/review/assets/" + s.asset().getId() + "/status-history",
                "/api/v1/review/versions/" + s.version().getId() + "/comments",
                "/api/v1/review/versions/" + s.version().getId() + "/download-url",
                "/api/v1/tasks/" + s.document().getId() + "/document",
                "/api/v1/tasks/" + s.document().getId() + "/document/versions",
                "/api/v1/tasks/" + s.document().getId() + "/document/comments")) {
            mockMvc.perform(get(path).header("Authorization", bearer(s.editor())))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(START_REQUIRED));
        }
        // Writing a comment is reading the thread too.
        mockMvc.perform(post("/api/v1/tasks/" + id + "/comments").with(csrf()).header("Authorization", bearer(s.editor()))
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("body", "hi", "visibility", "INTERNAL"))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(START_REQUIRED));

        // MCP: get_task / list_tasks / search_tasks answer the locked shape; get_task_activity is the 1550 tool error.
        String token = token(s.editor(), s.profile());
        Map<String, Object> viaMcp = structured(call(token, "get_task", Map.of("taskId", id)));
        assertLocked(viaMcp, s);
        Map<String, Object> listed = mcpRow(structured(call(token, "list_tasks", Map.of("workspaceId", s.workspace().getId()))), id);
        assertLocked(listed, s);
        Map<String, Object> found = mcpRow(structured(call(token, "search_tasks",
                Map.of("workspaceId", s.workspace().getId(), "query", "Cut_"))), id);
        assertLocked(found, s);
        String activity = call(token, "get_task_activity", Map.of("taskId", id));
        assertEquals(List.of(true), JsonPath.read(activity, "$..result.isError"));
        assertEquals(START_REQUIRED, ((Number) structured(activity).get("code")).intValue(), activity);

        // Opening the task never starts it.
        assertEquals(TaskStatusCatalog.ASSIGNED, reload(s.task()).getStatus());
        assertTrue(historyRepository.findByTaskIdOrderByCreatedAtAsc(id).isEmpty());
    }

    @Test
    void switchOn_ownerSupervisorAndManagerAreNeverGated_anotherEditorGainsNothing() throws Exception {
        Scene s = scene();
        settings(s, true);
        String id = s.task().getId();

        // Owner and Supervisor (ADMIN) reading the editor's unstarted task: everything, as today.
        for (User staff : List.of(s.owner(), s.admin())) {
            Map<String, Object> task = data(getOk(staff, "/api/v1/tasks/" + id));
            assertEquals(Boolean.FALSE, task.get("contentLocked"));
            assertEquals(SECRET, task.get("notesEn"));
            getOk(staff, "/api/v1/tasks/" + id + "/resources");
            getOk(staff, "/api/v1/tasks/" + id + "/comments");
            getOk(staff, "/api/v1/review/versions/" + s.version().getId() + "/comments");
        }
        // Their OWN unstarted tasks are not gated either: the Owner's, and a Supervisor who is the task's Manager.
        Task ownersTask = task(s, s.owner(), TaskKind.MEDIA, s.admin().getId());
        assertEquals(Boolean.FALSE, data(getOk(s.owner(), "/api/v1/tasks/" + ownersTask.getId())).get("contentLocked"));
        assertEquals(SECRET, data(getOk(s.owner(), "/api/v1/tasks/" + ownersTask.getId())).get("notesEn"));
        Task managersTask = task(s, s.admin(), TaskKind.MEDIA, s.admin().getId());
        assertEquals(Boolean.FALSE, data(getOk(s.admin(), "/api/v1/tasks/" + managersTask.getId())).get("contentLocked"));
        getOk(s.admin(), "/api/v1/tasks/" + managersTask.getId() + "/resources");

        // Another editor: the task still does not exist for them — no locked shape, no new right.
        for (String path : List.of("/api/v1/tasks/" + id, "/api/v1/tasks/" + id + "/resources",
                "/api/v1/tasks/" + id + "/comments")) {
            mockMvc.perform(get(path).header("Authorization", bearer(s.other()))).andExpect(status().isNotFound());
        }
        String othersList = getOk(s.other(), "/api/v1/workspaces/" + s.workspace().getId() + "/tasks");
        assertTrue(((List<?>) JsonPath.read(othersList, "$.data.content[?(@.id == '" + id + "')]")).isEmpty());
    }

    @Test
    void start_opensTheTaskOnce_recordsWhoAndWhen_aFailedStartKeepsTheLock_andARepeatIsNotASecondStart() throws Exception {
        Scene s = scene();
        settings(s, true);
        String id = s.task().getId();

        // Failed Starts: the wrong person, a stale version — the task stays Nhận task and locked.
        start(s.admin(), s.task(), null).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1129));
        start(s.other(), s.task(), null).andExpect(status().isNotFound());
        start(s.editor(), s.task(), 99).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1128));
        assertEquals(TaskStatusCatalog.ASSIGNED, reload(s.task()).getStatus());
        assertEquals(Boolean.TRUE, data(getOk(s.editor(), "/api/v1/tasks/" + id)).get("contentLocked"));
        mockMvc.perform(get("/api/v1/tasks/" + id + "/resources").header("Authorization", bearer(s.editor())))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(START_REQUIRED));

        // Start: Nhận task -> Đang thực hiện, and the answer is the full task.
        int version = reload(s.task()).getVersion();
        Map<String, Object> started = data(start(s.editor(), s.task(), version).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, started.get("status"));
        assertEquals(Boolean.FALSE, started.get("contentLocked"));
        assertEquals(SECRET, started.get("notesEn"));
        assertEquals(1, ((List<?>) started.get("resourceItems")).size());

        // Who and when: the status-history row of the move (actor + time), trigger GUIDED_BUTTON.
        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(id);
        assertEquals(1, rows.size());
        assertEquals(TaskStatusCatalog.ASSIGNED, rows.get(0).getFromStatus());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, rows.get(0).getToStatus());
        assertEquals(s.editor().getId(), rows.get(0).getChangedByUserId());
        assertEquals(TaskStatusHistory.Trigger.GUIDED_BUTTON, rows.get(0).getTrigger());
        assertNotNull(rows.get(0).getCreatedAt());

        // A repeated Start with the same (now stale) version — the double click — answers the started task, no second row.
        Map<String, Object> again = data(start(s.editor(), s.task(), version).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, again.get("status"));
        assertEquals(Boolean.FALSE, again.get("contentLocked"));
        assertEquals(1, historyRepository.findByTaskIdOrderByCreatedAtAsc(id).size());

        // After Start, a reload is still open, and so is every content endpoint.
        Map<String, Object> reloaded = data(getOk(s.editor(), "/api/v1/tasks/" + id));
        assertEquals(Boolean.FALSE, reloaded.get("contentLocked"));
        assertEquals(SECRET, reloaded.get("notesEn"));
        assertEquals(Boolean.FALSE, row(getOk(s.editor(), "/api/v1/workspaces/" + s.workspace().getId() + "/tasks"), id)
                .get("contentLocked"));
        getOk(s.editor(), "/api/v1/tasks/" + id + "/resources");
        getOk(s.editor(), "/api/v1/tasks/" + id + "/comments");
        getOk(s.editor(), "/api/v1/tasks/" + id + "/client-notes");
        getOk(s.editor(), "/api/v1/review/versions/" + s.version().getId() + "/comments");
        getOk(s.editor(), "/api/v1/review/assets/" + s.asset().getId() + "/versions");
    }

    @Test
    void theSwitch_offByDefault_changedLikeT4ByOwnerOrAdminOnly_audited() throws Exception {
        Scene s = scene();
        String url = "/api/v1/workspaces/" + s.workspace().getId() + "/settings";

        mockMvc.perform(get(url).header("Authorization", bearer(s.editor())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.requireStartToView").value(false));
        mockMvc.perform(patch(url).with(csrf()).header("Authorization", bearer(s.editor()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"requireStartToView\":true}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));

        mockMvc.perform(patch(url).with(csrf()).header("Authorization", bearer(s.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"requireStartToView\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requireStartToView").value(true))
                .andExpect(jsonPath("$.data.lockStatusForEditors").value(false));
        mockMvc.perform(get(url).header("Authorization", bearer(s.editor())))
                .andExpect(jsonPath("$.data.requireStartToView").value(true));
        mockMvc.perform(patch(url).with(csrf()).header("Authorization", bearer(s.owner()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"requireStartToView\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.requireStartToView").value(false));

        List<Map<String, Object>> audit = jdbc.queryForList("SELECT \"actorUserId\", \"afterData\"::text AS after "
                + "FROM \"AuditLog\" WHERE \"workspaceId\" = ? AND action = 'workspace.setting_changed' ORDER BY id",
                s.workspace().getId());
        assertEquals(2, audit.size(), audit.toString());
        assertEquals(s.admin().getId(), audit.get(0).get("actorUserId"));
        assertTrue(audit.get(0).get("after").toString().contains("\"setting\": \"requireStartToView\""), audit.toString());
        assertTrue(audit.get(0).get("after").toString().contains("\"value\": true"), audit.toString());
        assertEquals(s.owner().getId(), audit.get(1).get("actorUserId"));

        // Off again: the editor reads their unstarted task as today.
        assertEquals(Boolean.FALSE, data(getOk(s.editor(), "/api/v1/tasks/" + s.task().getId())).get("contentLocked"));
    }

    // ============================================================================================================ helpers

    private void assertLocked(Map<String, Object> task, Scene s) {
        assertEquals(Boolean.TRUE, task.get("contentLocked"), task.toString());
        assertEquals(s.task().getTitle(), task.get("title"));
        assertEquals(TaskStatusCatalog.ASSIGNED, task.get("status"));
        assertEquals(s.editor().getId(), task.get("assigneeId"));
        assertNotNull(task.get("version"));
        assertNotNull(task.get("deadline"));
        for (String field : List.of("notesEn", "notesVi", "references", "resources", "fileLink", "collectFilesLink",
                "submissionFolder", "productLink", "submitNote", "type", "value", "wageVND", "editorAmount", "editorCurrency",
                "jobPriceUSD", "clientPrice", "clientCurrency", "profitVND", "exchangeRate", "frameNote", "framePassword",
                "frameUsername", "clientFeedback", "clientReview", "rawFootageUrl", "payrollPeriodId")) {
            assertNull(task.get(field), field + " must be empty on a locked task: " + task);
        }
        for (String list : List.of("propertySet", "resourceItems")) {
            Object value = task.get(list);
            assertTrue(value == null || ((List<?>) value).isEmpty(), list + " must be empty: " + task);
        }
        assertFalse(task.toString().contains(SECRET), "no secret anywhere: " + task);
        assertFalse(task.toString().contains("secret.example"), "no link anywhere: " + task);
    }

    private Scene scene() {
        Profile profile = profileRepository.save(Profile.builder().name("SG_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("SG_WS_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User owner = newUser("owner");
        User admin = newUser("supervisor");
        User editor = newUser("editor");
        User other = newUser("other");
        member(ws, profile, owner, WorkspaceRole.OWNER, ProfileRole.OWNER);
        member(ws, profile, admin, WorkspaceRole.ADMIN, ProfileRole.ADMIN);
        member(ws, profile, editor, WorkspaceRole.MEMBER, ProfileRole.USER);
        member(ws, profile, other, WorkspaceRole.MEMBER, ProfileRole.USER);
        Scene partial = new Scene(profile, ws, owner, admin, editor, other, null, null, null, null);
        Task task = task(partial, editor, TaskKind.MEDIA, admin.getId());
        Task document = task(partial, editor, TaskKind.DOCUMENT, admin.getId());
        // Content of every kind: a resource item, a client note, a staff comment, a cut with a version.
        jdbc.update("INSERT INTO \"TaskResourceItem\" (id,\"taskId\",\"workspaceId\",slot,kind,url,\"sortOrder\",\"createdById\") "
                + "VALUES (?,?,?,'RAW_FOOTAGE','URL','https://secret.example/raw',0,?)",
                UUID.randomUUID().toString(), task.getId(), ws.getId(), admin.getId());
        jdbc.update("INSERT INTO \"TaskClientNote\" (id,\"taskId\",\"workspaceId\",source,body) VALUES (?,?,?,'PORTAL',?)",
                UUID.randomUUID().toString(), task.getId(), ws.getId(), SECRET + " client note");
        commentRepository.save(xyz.hustlytasker.portal.entity.TaskComment.builder().taskId(task.getId()).authorType("STAFF")
                .authorUserId(admin.getId()).visibility(xyz.hustlytasker.portal.entity.CommentVisibility.INTERNAL)
                .body(SECRET + " comment").createdAt(LocalDateTime.now()).build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder().workspaceId(ws.getId()).name("root")
                .path("/").depth(0).systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder().folderId(folder.getId()).workspaceId(ws.getId())
                .taskId(task.getId()).name("cut_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(admin.getId()).build());
        ReviewVersion version = versionRepository.save(ReviewVersion.builder().assetId(asset.getId()).versionNumber(1)
                .workspaceId(ws.getId()).fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(admin.getId()).build());
        ReviewAsset fresh = assetRepository.findById(asset.getId()).orElseThrow();
        fresh.setCurrentVersionId(version.getId());
        asset = assetRepository.save(fresh);
        return new Scene(profile, ws, owner, admin, editor, other, task, document, asset, version);
    }

    /** A not-started task assigned to {@code assignee}, full of content (notes, links, money, a submit note). */
    private Task task(Scene s, User assignee, TaskKind kind, String managerId) {
        return taskRepository.save(Task.builder().title("Cut_" + UUID.randomUUID()).workspaceId(s.workspace().getId())
                .profileId(s.profile().getId()).status(TaskStatusCatalog.ASSIGNED).kind(kind)
                .assigneeId(assignee.getId()).assignedById(s.admin().getId()).managerId(managerId)
                .deadline(DEADLINE).notesEn(SECRET).notesVi(SECRET + " vi").fileLink("https://secret.example/file")
                .collectFilesLink("https://secret.example/collect").submitNote(SECRET + " submit")
                .document(kind == TaskKind.DOCUMENT ? "<p>" + SECRET + " doc</p>" : null)
                .value(new BigDecimal("500000")).wageVND(new BigDecimal("500000")).jobPriceUSD(new BigDecimal("120"))
                .profitVND(new BigDecimal("900000")).isArchived(false).version(0).build());
    }

    private void settings(Scene s, boolean requireStart) throws Exception {
        mockMvc.perform(patch("/api/v1/workspaces/" + s.workspace().getId() + "/settings").with(csrf())
                        .header("Authorization", bearer(s.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("requireStartToView", requireStart))))
                .andExpect(status().isOk());
    }

    private ResultActions start(User user, Task task, Integer version) throws Exception {
        int v = version != null ? version : reload(task).getVersion();
        return mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/start").with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("version", v))));
    }

    private String getOk(User user, String path) throws Exception {
        return mockMvc.perform(get(path).header("Authorization", bearer(user)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(String body) {
        return (Map<String, Object>) objectMapper.readValue(body, Map.class).get("data");
    }

    private static Map<String, Object> row(String page, String id) {
        List<Map<String, Object>> rows = JsonPath.read(page, "$.data.content[?(@.id == '" + id + "')]");
        assertEquals(1, rows.size(), page);
        return rows.get(0);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mcpRow(Map<String, Object> result, String id) {
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        return items.stream().filter(i -> id.equals(i.get("id"))).findFirst()
                .orElseThrow(() -> new AssertionError("no row " + id + " in " + result));
    }

    private String token(User user, Profile profile) {
        String token = McpTokens.generate();
        tokenRepository.save(McpAccessToken.builder().userId(user.getId()).profileId(profile.getId()).name("sg")
                .tokenHash(McpTokens.hash(token)).displayHint(McpTokens.displayHint(token)).scope(McpTokenScope.READ)
                .sessionVersion(user.getSessionVersion()).createdAt(LocalDateTime.now().minusMinutes(1))
                .expiresAt(LocalDateTime.now().plusDays(90)).build());
        return token;
    }

    private String call(String token, String tool, Map<String, Object> arguments) throws Exception {
        Map<String, Object> request = Map.of("jsonrpc", "2.0", "id", 7, "method", "tools/call",
                "params", Map.of("name", tool, "arguments", arguments));
        return mockMvc.perform(post("/api/mcp").header("Authorization", "Bearer " + token).content(json(request))
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", "application/json, text/event-stream"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> structured(String body) {
        Map<String, Object> root = objectMapper.readValue(body, Map.class);
        Map<String, Object> result = (Map<String, Object>) root.get("result");
        assertNotNull(result, body);
        return (Map<String, Object>) result.get("structuredContent");
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private String json(Object body) {
        return objectMapper.writeValueAsString(body);
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private void member(Workspace ws, Profile profile, User user, WorkspaceRole role, ProfileRole profileRole) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(profileRole).build());
    }
}
