package xyz.hustlytasker.task;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.portal.entity.CommentVisibility;
import xyz.hustlytasker.portal.entity.TaskComment;
import xyz.hustlytasker.portal.repository.TaskCommentRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.support.TestAccess;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GET /profiles/{id}/tasks reads one query across the caller's folders (QA-OUTPUT/global-view/PLAN.md). Who sees what stays as a
 * folder's own list has it: every task of a folder they manage, their own elsewhere, nothing of a folder they are not in. What is
 * new: {@code finished} and {@code q}, and rows filled once per page.
 */
class GlobalTaskListIntegrationTest extends AbstractIntegrationTest {

    private static final BigDecimal WAGE = new BigDecimal("500000");

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskCommentRepository commentRepository;

    /** An agency: the caller manages {@code managed}, edits in {@code editing}, and is not in {@code foreign}. */
    private record Scene(Profile agency, User caller, User colleague, Workspace managed, Workspace editing, Workspace foreign) {
    }

    private User newUser(String prefix) {
        String suffix = UUID.randomUUID().toString();
        return userRepository.save(User.builder().username(prefix + "_" + suffix).email(prefix + "_" + suffix + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    private Workspace folder(Profile agency, String name) {
        return workspaceRepository.save(Workspace.builder().name(name + "_" + UUID.randomUUID()).profileId(agency.getId())
                .status(WorkspaceStatus.ACTIVE).build());
    }

    private void join(User user, Workspace folder, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(folder.getId()).role(role).build());
    }

    private Scene scene(String prefix) {
        Profile agency = profileRepository.save(Profile.builder().name(prefix + "_" + UUID.randomUUID()).build());
        User caller = newUser(prefix + "_caller");
        User colleague = newUser(prefix + "_colleague");
        for (User user : List.of(caller, colleague)) {
            profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(agency.getId()).role(ProfileRole.USER).build());
        }
        Workspace managed = folder(agency, "Managed");
        Workspace editing = folder(agency, "Editing");
        Workspace foreign = folder(agency, "Foreign");
        join(caller, managed, WorkspaceRole.ADMIN);
        join(caller, editing, WorkspaceRole.MEMBER);
        join(colleague, managed, WorkspaceRole.MEMBER);
        join(colleague, editing, WorkspaceRole.MEMBER);
        join(colleague, foreign, WorkspaceRole.MEMBER);
        return new Scene(agency, caller, colleague, managed, editing, foreign);
    }

    private Task task(Workspace folder, String title, String status, User assignee) {
        return taskRepository.save(Task.builder().title(title).workspaceId(folder.getId()).status(status)
                .assigneeId(assignee == null ? null : assignee.getId()).isArchived(false).version(0).build());
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    /** {@code params}: name, value, name, value. */
    private ResultActions list(Scene s, String... params) throws Exception {
        var request = get("/api/v1/profiles/" + s.agency().getId() + "/tasks").header("Authorization", bearer(s.caller()));
        for (int i = 0; i < params.length; i += 2) {
            request.param(params[i], params[i + 1]);
        }
        return mockMvc.perform(request);
    }

    private List<String> titles(Scene s, String... params) throws Exception {
        String body = list(s, params).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.data.content[*].title");
    }

    private Map<String, Object> row(Scene s, String title) throws Exception {
        String body = list(s).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> rows = JsonPath.read(body, "$.data.content[?(@.title == '" + title + "')]");
        assertEquals(1, rows.size(), title);
        return rows.getFirst();
    }

    @Test
    void readsEveryTaskOfAManagedFolderAndOnlyOwnTasksElsewhere() throws Exception {
        Scene s = scene("global_scope");
        task(s.managed(), "Managed, mine", TaskStatusCatalog.IN_PROGRESS, s.caller());
        task(s.managed(), "Managed, theirs", TaskStatusCatalog.IN_PROGRESS, s.colleague());
        task(s.managed(), "Managed, nobody", TaskStatusCatalog.WAITING_FOR_ASSIGN, null);
        task(s.editing(), "Editing, mine", TaskStatusCatalog.IN_PROGRESS, s.caller());
        task(s.editing(), "Editing, theirs", TaskStatusCatalog.IN_PROGRESS, s.colleague());
        task(s.editing(), "Editing, nobody", TaskStatusCatalog.WAITING_FOR_ASSIGN, null);
        task(s.foreign(), "Foreign, theirs", TaskStatusCatalog.IN_PROGRESS, s.colleague());
        Task archived = task(s.managed(), "Archived", TaskStatusCatalog.IN_PROGRESS, s.caller());
        archived.setIsArchived(true);
        taskRepository.save(archived);

        assertEquals(Set.of("Managed, mine", "Managed, theirs", "Managed, nobody", "Editing, mine"), new HashSet<>(titles(s)));
        list(s).andExpect(jsonPath("$.data.totalElements").value(4));
    }

    @Test
    void anAgencyMemberInNoFolderGetsAnEmptyPage() throws Exception {
        Scene s = scene("global_none");
        workspaceMemberRepository.deleteAll(workspaceMemberRepository.findByUserIdInProfile(s.caller().getId(), s.agency().getId()));
        task(s.managed(), "Not for them", TaskStatusCatalog.IN_PROGRESS, s.caller());

        list(s).andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
    }

    @Test
    void finishedSplitsOpenFromCompleted() throws Exception {
        Scene s = scene("global_finished");
        task(s.managed(), "Open", TaskStatusCatalog.IN_PROGRESS, s.colleague());
        task(s.managed(), "Done", TaskStatusCatalog.COMPLETED, s.colleague());
        task(s.editing(), "My done", TaskStatusCatalog.COMPLETED, s.caller());
        task(s.editing(), "Their done", TaskStatusCatalog.COMPLETED, s.colleague());
        Task cancelled = task(s.managed(), "Cancelled", TaskStatusCatalog.CANCELLED, s.colleague());
        cancelled.setIsArchived(true);
        taskRepository.save(cancelled);

        assertEquals(List.of("Open"), titles(s, "finished", "false"));
        assertEquals(Set.of("Done", "My done"), new HashSet<>(titles(s, "finished", "true")));
        assertEquals(3, titles(s).size());
        list(s, "finished", "true", "size", "1").andExpect(jsonPath("$.data.totalElements").value(2));
    }

    @Test
    void qFindsTitlesIgnoringCaseAndTakesItsWildcardsLiterally() throws Exception {
        Scene s = scene("global_q");
        task(s.managed(), "Summer Reel", TaskStatusCatalog.COMPLETED, s.colleague());
        task(s.managed(), "100% done", TaskStatusCatalog.IN_PROGRESS, s.colleague());
        task(s.managed(), "Winter", TaskStatusCatalog.IN_PROGRESS, s.colleague());
        task(s.editing(), "summer of theirs", TaskStatusCatalog.IN_PROGRESS, s.colleague());

        assertEquals(List.of("Summer Reel"), titles(s, "q", "SUMMER"));
        assertEquals(List.of("Summer Reel"), titles(s, "q", "reel", "finished", "true"));
        assertEquals(List.of(), titles(s, "q", "reel", "finished", "false"));
        assertEquals(List.of("100% done"), titles(s, "q", "%"));
        assertEquals(3, titles(s, "q", "  ").size(), "blank is no search");
    }

    @Test
    void peopleFiltersNarrowManagedFoldersAndNeverWidenTheOthers() throws Exception {
        Scene s = scene("global_people");
        task(s.managed(), "Managed, mine", TaskStatusCatalog.IN_PROGRESS, s.caller());
        task(s.managed(), "Managed, theirs", TaskStatusCatalog.IN_PROGRESS, s.colleague());
        task(s.managed(), "Managed, nobody", TaskStatusCatalog.WAITING_FOR_ASSIGN, null);
        task(s.editing(), "Editing, mine", TaskStatusCatalog.IN_PROGRESS, s.caller());
        task(s.editing(), "Editing, theirs", TaskStatusCatalog.IN_PROGRESS, s.colleague());

        assertEquals(Set.of("Managed, theirs", "Editing, mine"), new HashSet<>(titles(s, "assigneeIds", s.colleague().getId())));
        assertEquals(Set.of("Managed, theirs", "Editing, mine"), new HashSet<>(titles(s, "assigneeId", s.colleague().getId())));
        assertEquals(Set.of("Managed, nobody", "Editing, mine"), new HashSet<>(titles(s, "assigneeIds", "UNASSIGNED")));
    }

    @Test
    void pagesAcrossFoldersInAStableOrderWithAnExactTotal() throws Exception {
        Scene s = scene("global_pages");
        LocalDateTime base = LocalDateTime.of(2026, 3, 1, 8, 0);
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            Workspace folder = i % 2 == 0 ? s.managed() : s.editing();
            Task task = task(folder, "Row " + i, TaskStatusCatalog.IN_PROGRESS, s.caller());
            jdbc.update("UPDATE \"Task\" SET \"createdAt\" = ? WHERE id = ?", base.plusHours(i), task.getId());
            expected.addFirst("Row " + i);
        }

        List<String> seen = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            seen.addAll(titles(s, "size", "3", "page", String.valueOf(page)));
        }
        assertEquals(expected, seen, "newest first across folders, every row once");
        list(s, "size", "3", "page", "2").andExpect(jsonPath("$.data.totalElements").value(7))
                .andExpect(jsonPath("$.data.totalPages").value(3))
                .andExpect(jsonPath("$.data.last").value(true));

        assertEquals(expected.reversed(), titles(s, "size", "7", "sort", "createdAt,asc"));
        list(s, "sort", "clientPrice,asc").andExpect(status().isBadRequest());
    }

    @Test
    void moneyFollowsTheFolderOfEachRow() throws Exception {
        Scene s = scene("global_money");
        Workspace second = folder(s.agency(), "Second");
        join(s.caller(), second, WorkspaceRole.ADMIN);
        join(s.colleague(), second, WorkspaceRole.MEMBER);
        TestAccess.grant(jdbc, s.managed().getId(), s.caller().getId(), "VIEW_MONEY");
        for (Task task : List.of(task(s.managed(), "Shown", TaskStatusCatalog.IN_PROGRESS, s.colleague()),
                task(second, "Masked", TaskStatusCatalog.IN_PROGRESS, s.colleague()),
                task(second, "My pay", TaskStatusCatalog.IN_PROGRESS, s.caller()))) {
            task.setWageVND(WAGE);
            taskRepository.save(task);
        }

        assertEquals(0, new BigDecimal(String.valueOf(row(s, "Shown").get("wageVND"))).compareTo(WAGE));
        assertNull(row(s, "Masked").get("wageVND"));
        assertEquals(0, new BigDecimal(String.valueOf(row(s, "My pay").get("wageVND"))).compareTo(WAGE), "their own pay, as on the folder's list");
    }

    @Test
    void aRowCarriesTheSameTagsAndResourcesAsOnItsFoldersList() throws Exception {
        Scene s = scene("global_rows");
        Task task = task(s.managed(), "Tagged", TaskStatusCatalog.IN_PROGRESS, s.colleague());
        task(s.managed(), "Other", TaskStatusCatalog.IN_PROGRESS, s.colleague());
        Task elsewhere = task(s.editing(), "Elsewhere", TaskStatusCatalog.IN_PROGRESS, s.caller());
        String tag = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO \"TagCategory\" (id, name, \"profileId\", \"userId\", \"workspaceId\", \"updatedAt\") VALUES (?,?,?,?,?,now())",
                tag, "Urgent", s.agency().getId(), s.caller().getId(), s.managed().getId());
        jdbc.update("INSERT INTO \"TaskTag\" (id, \"taskId\", \"tagCategoryId\") VALUES (?,?,?)", UUID.randomUUID().toString(), task.getId(), tag);
        for (Task linked : List.of(task, elsewhere)) {
            jdbc.update("INSERT INTO \"TaskResourceItem\" (id, \"taskId\", \"workspaceId\", slot, kind, url, \"sortOrder\") VALUES (?,?,?,'RAW_FOOTAGE','URL',?,0)",
                    UUID.randomUUID().toString(), linked.getId(), linked.getWorkspaceId(), "https://raw.example/" + linked.getTitle());
        }

        Map<String, Object> tagged = row(s, "Tagged");
        assertEquals("Urgent", JsonPath.read(tagged, "$.tags[0].name"));
        assertEquals("https://raw.example/Tagged", tagged.get("rawFootageUrl"));
        assertEquals(1, tagged.get("rawResourceCount"));
        assertEquals(1, ((List<?>) tagged.get("resourceItems")).size());
        assertEquals("https://raw.example/Elsewhere", row(s, "Elsewhere").get("rawFootageUrl"));
        assertEquals(List.of(), row(s, "Other").get("tags"));
        assertEquals(List.of(), row(s, "Other").get("resourceItems"));

        String folderList = mockMvc.perform(get("/api/v1/workspaces/" + s.managed().getId() + "/tasks").header("Authorization", bearer(s.caller())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> same = JsonPath.read(folderList, "$.data.content[?(@.title == 'Tagged')]");
        assertEquals(tagged.get("rawFootageUrl"), same.getFirst().get("rawFootageUrl"));
        assertEquals(tagged.get("tags"), same.getFirst().get("tags"));
        assertEquals(tagged.get("resourceItems"), same.getFirst().get("resourceItems"));
    }

    @Test
    void theStartGateClosesARowInTheFolderThatAsksForIt() throws Exception {
        Scene s = scene("global_gate");
        jdbc.update("INSERT INTO \"WorkspaceSettings\" (\"workspaceId\", \"requireStartToView\", \"updatedAt\") VALUES (?, true, now()) "
                + "ON CONFLICT (\"workspaceId\") DO UPDATE SET \"requireStartToView\" = true", s.editing().getId());
        Task gated = task(s.editing(), "Gated", TaskStatusCatalog.ASSIGNED, s.caller());
        jdbc.update("INSERT INTO \"TaskResourceItem\" (id, \"taskId\", \"workspaceId\", slot, kind, url, \"sortOrder\") VALUES (?,?,?,'RAW_FOOTAGE','URL','https://secret.example',0)",
                UUID.randomUUID().toString(), gated.getId(), s.editing().getId());
        task(s.editing(), "Under way", TaskStatusCatalog.IN_PROGRESS, s.caller());
        task(s.managed(), "Open to them", TaskStatusCatalog.ASSIGNED, s.caller());

        Map<String, Object> locked = row(s, "Gated");
        assertEquals(true, locked.get("contentLocked"));
        assertNull(locked.get("rawFootageUrl"));
        assertEquals(List.of(), locked.get("resourceItems"));
        assertEquals(List.of(), locked.get("tags"));
        assertFalse((Boolean) row(s, "Under way").get("contentLocked"));
        assertFalse((Boolean) row(s, "Open to them").get("contentLocked"), "another folder that does not ask for it");
    }

    @Test
    void unreadCountsLookOnlyAtTheAskedTasks() throws Exception {
        Scene s = scene("global_unread");
        Task mine = task(s.editing(), "Mine", TaskStatusCatalog.IN_PROGRESS, s.caller());
        Task theirs = task(s.editing(), "Theirs", TaskStatusCatalog.IN_PROGRESS, s.colleague());
        Task elsewhere = task(s.foreign(), "Elsewhere", TaskStatusCatalog.IN_PROGRESS, s.colleague());
        for (Task task : List.of(mine, theirs, elsewhere)) {
            commentRepository.save(TaskComment.builder().taskId(task.getId()).authorType("STAFF").authorUserId(s.colleague().getId())
                    .visibility(CommentVisibility.INTERNAL).body("Hello").createdAt(LocalDateTime.now()).build());
        }

        String body = mockMvc.perform(get("/api/v1/workspaces/" + s.editing().getId() + "/comments/unread-counts")
                        .param("taskIds", mine.getId(), theirs.getId(), elsewhere.getId()).header("Authorization", bearer(s.caller())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        Map<String, Object> counts = JsonPath.read(body, "$.data");
        assertEquals(1, counts.get(mine.getId()), "their own task");
        assertFalse(counts.containsKey(theirs.getId()), "another editor's task");
        assertFalse(counts.containsKey(elsewhere.getId()), "a task of another folder");
    }
}
