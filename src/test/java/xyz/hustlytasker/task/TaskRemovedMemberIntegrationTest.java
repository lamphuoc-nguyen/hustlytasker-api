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
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.scheduler.TaskDeadlineNotifier;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * UX core-flow D13 end to end on Postgres (owner decision, 2026-10-21): a member removed from a folder or from the agency
 * keeps their name on their tasks with a marker, is not sent back to the queue, and gets no task notices.
 * <ul>
 *   <li>The real removal routes ({@code DELETE /workspaces/{ws}/members/{u}}, {@code DELETE /profiles/{p}/cross-team-access/{u}})
 *       leave the task assigned, in its status.</li>
 *   <li>Every task read the web uses carries {@code assigneeRemoved / assigneeRemovedFrom / assigneeRemovedName} and the
 *       {@code manager*} twins: the detail, the folder list (List and Board), Global View and the marketplace pool.</li>
 *   <li>Four people cases: a member (no marker), removed from the folder ({@code FOLDER}), removed from the agency
 *       ({@code AGENCY}), a locked account still on the folder (no marker — membership is intact — and no notices).</li>
 *   <li>An Editor reads the same marker on their own task and nothing else in the payload changes; another Editor still
 *       cannot read the task.</li>
 *   <li>Notices: the overdue sweep, the "taken off the task" notice and the comment action item's "done" notice skip the
 *       removed person; the Manager still hears.</li>
 * </ul>
 */
class TaskRemovedMemberIntegrationTest extends AbstractIntegrationTest {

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
    @Autowired private TaskDeadlineNotifier taskDeadlineNotifier;

    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 12, 31, 18, 0);
    private static final Set<String> MARKER = Set.of("assigneeRemoved", "assigneeRemovedFrom", "assigneeRemovedName",
            "managerRemoved", "managerRemovedFrom", "managerRemovedName");

    /** owner = agency OWNER + folder OWNER · supervisor = agency USER + folder ADMIN (the task's Manager) · editors = USER + MEMBER. */
    private record Scene(Profile profile, Workspace workspace, User owner, User supervisor, User editor, User otherEditor,
                         Task task) {
    }

    private enum Removal { NONE, FOLDER, AGENCY }

    // ======================================================================================================== the marker

    @Test
    void aMemberCarriesNoMarker() throws Exception {
        Scene s = scene();

        Map<String, Object> detail = detail(s.owner(), s.task());
        assertEquals(false, detail.get("assigneeRemoved"));
        assertNull(detail.get("assigneeRemovedFrom"));
        assertNull(detail.get("assigneeRemovedName"));
        assertEquals(false, detail.get("managerRemoved"));
        assertNull(detail.get("managerRemovedFrom"));
        assertNull(detail.get("managerRemovedName"));
        Map<String, Object> row = folderRow(s.owner(), s);
        assertEquals(false, row.get("assigneeRemoved"));
        assertEquals(false, row.get("managerRemoved"));
    }

    @Test
    void removedFromTheFolder_staysOnTheTaskInItsStatus_andEveryReadSaysFolder() throws Exception {
        Scene s = scene();

        remove(s, s.editor(), Removal.FOLDER);

        assertKeptOnTheTask(s);
        for (Map<String, Object> read : List.of(detail(s.owner(), s.task()), detail(s.supervisor(), s.task()),
                folderRow(s.owner(), s), folderRow(s.supervisor(), s), globalRow(s.owner(), s))) {
            assertEquals(true, read.get("assigneeRemoved"), read.toString());
            assertEquals("FOLDER", read.get("assigneeRemovedFrom"));
            assertEquals("Lan Editor", read.get("assigneeRemovedName"));
            assertEquals(false, read.get("managerRemoved"));
            assertNull(read.get("managerRemovedName"));
        }
    }

    @Test
    void removedFromTheAgency_staysOnTheTaskInItsStatus_andEveryReadSaysAgency() throws Exception {
        Scene s = scene();

        remove(s, s.editor(), Removal.AGENCY);

        assertFalse(workspaceMemberRepository.existsByUserIdAndWorkspaceId(s.editor().getId(), s.workspace().getId()),
                "removing from the agency removed the folder row too");
        assertKeptOnTheTask(s);
        for (Map<String, Object> read : List.of(detail(s.owner(), s.task()), folderRow(s.owner(), s), globalRow(s.owner(), s))) {
            assertEquals(true, read.get("assigneeRemoved"), read.toString());
            assertEquals("AGENCY", read.get("assigneeRemovedFrom"));
            assertEquals("Lan Editor", read.get("assigneeRemovedName"));
        }
    }

    /** Locking is a platform admin's act and keeps the membership: no marker. The notices are another matter (below). */
    @Test
    void aLockedAccountStillOnTheFolderCarriesNoMarker() throws Exception {
        Scene s = scene();
        jdbc.update("UPDATE \"User\" SET role = 'LOCKED' WHERE id = ?", s.editor().getId());

        Map<String, Object> detail = detail(s.owner(), s.task());
        assertEquals(false, detail.get("assigneeRemoved"));
        assertNull(detail.get("assigneeRemovedName"));
        assertEquals(false, folderRow(s.owner(), s).get("assigneeRemoved"));
    }

    /**
     * An Editor reads their own task: after their Manager is removed from the folder they see the same marker as the Owner,
     * and every other field of the payload is exactly as before (no new data). Another Editor still cannot read the task.
     * The marketplace pool (read by every member) carries the Manager's marker too.
     */
    @Test
    void anEditorSeesTheSameMarker_andNothingElseChanges() throws Exception {
        Scene s = scene();
        Task pool = taskRepository.save(Task.builder().title("Pool_" + UUID.randomUUID()).workspaceId(s.workspace().getId())
                .profileId(s.profile().getId()).status(TaskStatusCatalog.WAITING_FOR_ASSIGN).kind(TaskKind.MEDIA)
                .managerId(s.supervisor().getId()).deadline(DEADLINE).value(BigDecimal.ZERO).isArchived(false).version(0).build());
        Map<String, Object> detailBefore = detail(s.editor(), s.task());
        Map<String, Object> rowBefore = folderRow(s.editor(), s);

        remove(s, s.supervisor(), Removal.FOLDER);

        Map<String, Object> detailAfter = detail(s.editor(), s.task());
        Map<String, Object> rowAfter = folderRow(s.editor(), s);
        for (Map<String, Object> read : List.of(detailAfter, rowAfter, detail(s.owner(), s.task()))) {
            assertEquals(true, read.get("managerRemoved"), read.toString());
            assertEquals("FOLDER", read.get("managerRemovedFrom"));
            assertEquals("Mai Supervisor", read.get("managerRemovedName"));
            assertEquals(false, read.get("assigneeRemoved"));
        }
        assertEquals(withoutMarker(detailBefore), withoutMarker(detailAfter), "the Editor's task payload is unchanged");
        assertEquals(withoutMarker(rowBefore), withoutMarker(rowAfter), "the Editor's list row is unchanged");
        assertTrue(detailAfter.keySet().containsAll(MARKER));

        read(s.otherEditor(), s.task()).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1125));

        Map<String, Object> poolRow = row(mockMvc.perform(get("/api/v1/workspaces/" + s.workspace().getId() + "/marketplace/tasks")
                .header("Authorization", bearer(s.otherEditor()))), pool.getId());
        assertEquals(true, poolRow.get("managerRemoved"));
        assertEquals("Mai Supervisor", poolRow.get("managerRemovedName"));
        assertEquals(false, poolRow.get("assigneeRemoved"));
    }

    // ======================================================================================================= the notices

    /**
     * The overdue sweep (written by the task module itself) and the "taken off the task" notice (the shared staff-notice
     * path) skip an editor removed from the folder or the agency, and a locked one; a member hears both. The Manager always
     * hears the overdue notice.
     */
    @Test
    void noTaskNoticeReachesARemovedOrLockedEditor_theManagerStillHears() throws Exception {
        for (String editorCase : List.of("member", "folder", "agency", "locked")) {
            Scene s = scene();
            switch (editorCase) {
                case "folder" -> remove(s, s.editor(), Removal.FOLDER);
                case "agency" -> remove(s, s.editor(), Removal.AGENCY);
                case "locked" -> jdbc.update("UPDATE \"User\" SET role = 'LOCKED' WHERE id = ?", s.editor().getId());
                default -> { }
            }
            int told = "member".equals(editorCase) ? 1 : 0;

            taskDeadlineNotifier.productionOverdue(reload(s.task()), TaskStatusCatalog.IN_PROGRESS);
            assertEquals(told, notices(s.editor(), s.task(), "TASK_OVERDUE"), editorCase + ": the editor's overdue notice");
            assertEquals(1, notices(s.supervisor(), s.task(), "TASK_OVERDUE"), editorCase + ": the Manager's overdue notice");

            mockMvc.perform(delete("/api/v1/tasks/" + s.task().getId() + "/assignee").with(csrf())
                            .param("version", String.valueOf(reload(s.task()).getVersion()))
                            .header("Authorization", bearer(s.supervisor())))
                    .andExpect(status().isOk());
            assertEquals(told, notices(s.editor(), s.task(), "TASK_UNASSIGNED"), editorCase + ": taken off the task");
        }
    }

    /** The comment action item's "done" notice goes to whoever handed it out — not once they have left the folder. */
    @Test
    void theActionItemsAssignerIsNotToldItWasDone_onceRemoved() throws Exception {
        for (boolean removed : new boolean[]{false, true}) {
            Scene s = scene();
            String commentId = JsonPath.read(mockMvc.perform(post("/api/v1/tasks/" + s.task().getId() + "/comments").with(csrf())
                            .header("Authorization", bearer(s.supervisor())).contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("body", "Tighten the intro", "visibility", "INTERNAL"))))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.data.id");
            mockMvc.perform(post("/api/v1/comments/" + commentId + "/assign").with(csrf())
                            .header("Authorization", bearer(s.supervisor())).contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("assigneeUserId", s.editor().getId()))))
                    .andExpect(status().isOk());
            if (removed) {
                remove(s, s.supervisor(), Removal.FOLDER);
            }

            mockMvc.perform(post("/api/v1/comments/" + commentId + "/resolve").with(csrf())
                            .header("Authorization", bearer(s.editor())))
                    .andExpect(status().isOk());

            assertEquals(removed ? 0 : 1, jdbc.queryForObject("SELECT count(*) FROM \"Notification\" WHERE \"userId\" = ? "
                    + "AND type::text = 'COMMENT_RESOLVED'", Integer.class, s.supervisor().getId()),
                    removed ? "the assigner left the folder: not told" : "the assigner is told");
        }
    }

    // ========================================================================================================== helpers

    private void assertKeptOnTheTask(Scene s) {
        Task stored = reload(s.task());
        assertEquals(s.editor().getId(), stored.getAssigneeId(), "D13: no return to the queue");
        assertEquals(TaskStatusCatalog.IN_PROGRESS, stored.getStatus());
        assertEquals(s.supervisor().getId(), stored.getManagerId());
    }

    private void remove(Scene s, User who, Removal removal) throws Exception {
        String path = removal == Removal.AGENCY
                ? "/api/v1/profiles/" + s.profile().getId() + "/cross-team-access/" + who.getId()
                : "/api/v1/workspaces/" + s.workspace().getId() + "/members/" + who.getId();
        mockMvc.perform(delete(path).with(csrf()).header("Authorization", bearer(s.owner()))).andExpect(status().isOk());
    }

    private Map<String, Object> withoutMarker(Map<String, Object> payload) {
        Map<String, Object> copy = new HashMap<>(payload);
        MARKER.forEach(copy::remove);
        return copy;
    }

    private ResultActions read(User user, Task task) throws Exception {
        return mockMvc.perform(get("/api/v1/tasks/" + task.getId()).header("Authorization", bearer(user)));
    }

    private Map<String, Object> detail(User user, Task task) throws Exception {
        return JsonPath.read(read(user, task).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.data");
    }

    private Map<String, Object> folderRow(User user, Scene s) throws Exception {
        return row(mockMvc.perform(get("/api/v1/workspaces/" + s.workspace().getId() + "/tasks")
                .header("Authorization", bearer(user))), s.task().getId());
    }

    private Map<String, Object> globalRow(User user, Scene s) throws Exception {
        return row(mockMvc.perform(get("/api/v1/profiles/" + s.profile().getId() + "/tasks")
                .header("Authorization", bearer(user))), s.task().getId());
    }

    private Map<String, Object> row(ResultActions list, String taskId) throws Exception {
        String json = list.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> rows = JsonPath.read(json, "$.data.content[?(@.id == '" + taskId + "')]");
        assertEquals(1, rows.size(), json);
        return rows.get(0);
    }

    private int notices(User user, Task task, String type) {
        return jdbc.queryForObject("SELECT count(*) FROM \"Notification\" WHERE \"userId\" = ? AND \"taskId\" = ? "
                + "AND type::text = ?", Integer.class, user.getId(), task.getId(), type);
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private Scene scene() {
        Profile profile = profileRepository.save(Profile.builder().name("D13_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.saveAndFlush(Workspace.builder().name("WS_D13_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        User owner = person(profile, ws, "owner", null, ProfileRole.OWNER, WorkspaceRole.OWNER);
        User supervisor = person(profile, ws, "supervisor", "Mai Supervisor", ProfileRole.USER, WorkspaceRole.ADMIN);
        User editor = person(profile, ws, "editor", "Lan Editor", ProfileRole.USER, WorkspaceRole.MEMBER);
        User other = person(profile, ws, "other", null, ProfileRole.USER, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder().title("Cut_" + UUID.randomUUID()).workspaceId(ws.getId())
                .profileId(profile.getId()).status(TaskStatusCatalog.IN_PROGRESS).kind(TaskKind.MEDIA)
                .assigneeId(editor.getId()).assignedById(supervisor.getId()).managerId(supervisor.getId())
                .deadline(DEADLINE).value(BigDecimal.ZERO).isArchived(false).version(0).build());
        return new Scene(profile, ws, owner, supervisor, editor, other, task);
    }

    private User person(Profile profile, Workspace ws, String prefix, String displayName, ProfileRole agencyRole,
                        WorkspaceRole folderRole) {
        String username = prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .displayName(displayName).role(UserRole.USER).sessionVersion(0).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(agencyRole).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(folderRole).build());
        return user;
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
