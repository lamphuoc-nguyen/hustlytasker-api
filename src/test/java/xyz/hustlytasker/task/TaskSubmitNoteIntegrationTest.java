package xyz.hustlytasker.task;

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
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * UX core-flow B4r and B1 end to end on Postgres (V101):
 * <ul>
 *   <li>B4r — the guided Submit's note lands on the task with its time and author, a Submit without one clears it, the
 *       editor's own delivery move carries its note, a manager's move never touches it; {@code productLinkSource} says who
 *       wrote the delivery link. Read back by the Editor (assignee) and the Supervisor (ADMIN); another Editor gets 1125
 *       like for any task that is not theirs.</li>
 *   <li>B1 — the task list says {@code clientApproved} for AWAITING / CHANGES / APPROVED / none, for the Editor's list and the
 *       Owner's alike, and still carries no raw client mark.</li>
 *   <li>BE-REVIEW — the note leaves with its editor (a new assignee, unassign, return and claim drop it; the same editor
 *       keeps it), and a status move's notes have the guided Submit's 5000-character cap, in bulk too.</li>
 * </ul>
 */
class TaskSubmitNoteIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;

    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 12, 31, 18, 0);
    private static final String LINK = "https://drive.example.com/b4r-cut";

    private record Scene(Workspace workspace, User owner, User admin, User editor, User otherEditor, Task task) {
    }

    // ============================================================================================ B4r: the submit note

    @Test
    void anEditorsSubmitNoteIsOnTheTask_forTheEditorAndTheSupervisor_andNoOtherEditor() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);

        guided(s.editor(), s.task(), "submit", Map.of("productLink", LINK, "notes", "  Colour fixed in the intro  "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A2))
                .andExpect(jsonPath("$.data.submitNote").value("Colour fixed in the intro"))
                .andExpect(jsonPath("$.data.submitNoteById").value(s.editor().getId()))
                .andExpect(jsonPath("$.data.submitNoteAt").isNotEmpty())
                // §9.4: the editor's own submit by link is internal — the send will replace it with the review link.
                .andExpect(jsonPath("$.data.productLinkSource").value("EDITOR"));

        Task stored = reload(s.task());
        assertEquals("Colour fixed in the intro", stored.getSubmitNote());
        assertNotNull(stored.getSubmitNoteAt());
        assertEquals(s.editor().getId(), stored.getSubmitNoteById());

        for (User reader : new User[]{s.editor(), s.admin(), s.owner()}) {
            read(reader, s.task())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.submitNote").value("Colour fixed in the intro"))
                    .andExpect(jsonPath("$.data.submitNoteById").value(s.editor().getId()))
                    .andExpect(jsonPath("$.data.productLinkSource").value("EDITOR"));
        }
        // No new reader: another Editor of the same board is told the task does not exist, as before.
        read(s.otherEditor(), s.task())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1125));
    }

    @Test
    void aSubmitWithoutANoteClears_andAManagersMoveWithNotesNeverTouchesIt() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);
        // S3B-003: a hand-in carries its delivery link (or a cut)
        guided(s.editor(), s.task(), "submit", Map.of("notes", "First round", "productLink", LINK)).andExpect(status().isOk());

        // A manager's move with notes (to the editor's notice) is no submission: the note stays.
        move(s.admin(), s.task(), TaskStatusCatalog.IN_PROGRESS, Map.of("notes", "Please redo the end card")).andExpect(status().isOk());
        assertEquals("First round", reload(s.task()).getSubmitNote());

        // The next Submit carries no note: the old one must not read as current.
        guided(s.editor(), s.task(), "submit", Map.of())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submitNote").value(nullValue()))
                .andExpect(jsonPath("$.data.submitNoteAt").value(nullValue()))
                .andExpect(jsonPath("$.data.submitNoteById").value(nullValue()));
        Task cleared = reload(s.task());
        assertNull(cleared.getSubmitNote());
        assertNull(cleared.getSubmitNoteAt());
        assertNull(cleared.getSubmitNoteById());
    }

    @Test
    void theEditorsOwnDeliveryByLinkCarriesItsNote_andAManagersTypedLinkIsTheManagers() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);

        move(s.editor(), s.task(), TaskStatusCatalog.REVISION, Map.of("productLink", LINK, "notes", "Rendered at 4K"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submitNote").value("Rendered at 4K"))
                .andExpect(jsonPath("$.data.submitNoteById").value(s.editor().getId()))
                .andExpect(jsonPath("$.data.productLinkSource").value("EDITOR"));

        // A Supervisor types a delivery link on a move: theirs, kept by the send and shown to the client.
        move(s.admin(), s.task(), TaskStatusCatalog.REVIEW_A2, Map.of("productLink", "https://frame.example/final"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.productLinkSource").value("MANAGER"))
                .andExpect(jsonPath("$.data.submitNote").value("Rendered at 4K"));
    }

    /**
     * BE-REVIEW: a note belongs to the assignment it was written in. Re-assigning the same editor keeps it; a new assignee,
     * an unassign, a return to the marketplace and a claim each start without it — a queued task is readable by every
     * MEMBER of the pool, and the next editor must not read the last one's note as their own submission.
     */
    @Test
    void aNoteLeavesWithItsEditor_reassignUnassignReturnAndClaimDropIt_theSameEditorKeepsIt() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);
        // S3B-003: a hand-in carries its delivery link (or a cut)
        guided(s.editor(), s.task(), "submit", Map.of("notes", "First round", "productLink", LINK)).andExpect(status().isOk());

        assign(s.admin(), s.task(), s.editor())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submitNote").value("First round"));
        assertEquals(s.editor().getId(), reload(s.task()).getSubmitNoteById(), "the same editor keeps their note");

        assign(s.admin(), s.task(), s.otherEditor())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submitNote").value(nullValue()))
                .andExpect(jsonPath("$.data.submitNoteById").value(nullValue()));
        assertNoNote(s.task());

        notedBy(s.task(), s.otherEditor());
        mockMvc.perform(delete("/api/v1/tasks/" + s.task().getId() + "/assignee").with(csrf())
                        .param("version", String.valueOf(reload(s.task()).getVersion()))
                        .header("Authorization", bearer(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submitNote").value(nullValue()));
        assertNoNote(s.task());

        // Back in the pool with a stray note (e.g. a row from before this rule): the claimer starts without it.
        notedBy(s.task(), s.otherEditor());
        mockMvc.perform(post("/api/v1/tasks/" + s.task().getId() + "/claim").with(csrf())
                        .header("Authorization", bearer(s.editor())).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", reload(s.task()).getVersion()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submitNote").value(nullValue()));
        assertNoNote(s.task());

        // Claimed from the marketplace a moment ago, then returned: the note does not stay behind for the next one.
        notedBy(s.task(), s.editor());
        mockMvc.perform(post("/api/v1/tasks/" + s.task().getId() + "/return").with(csrf())
                        .header("Authorization", bearer(s.editor())).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", reload(s.task()).getVersion()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submitNote").value(nullValue()));
        assertNoNote(s.task());
    }

    /** BE-REVIEW: the status move now stores its notes on the task — the same 5000-character cap as the guided Submit. */
    @Test
    void notesOverTheCapAreRefused_onTheMoveAndInBulk_andNothingIsStored() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);
        String tooLong = "x".repeat(5_001);

        move(s.editor(), s.task(), TaskStatusCatalog.REVISION, Map.of("productLink", LINK, "notes", tooLong))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.data.notes").isNotEmpty());
        mockMvc.perform(post("/api/v1/workspaces/" + s.workspace().getId() + "/tasks/bulk/status").with(csrf())
                        .header("Authorization", bearer(s.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("status", TaskStatusCatalog.REVIEW_A2, "notes", tooLong,
                                "items", java.util.List.of(Map.of("taskId", s.task().getId(),
                                        "version", reload(s.task()).getVersion()))))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.notes").isNotEmpty());
        Task unchanged = reload(s.task());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, unchanged.getStatus());
        assertNull(unchanged.getSubmitNote());

        // At the cap it goes through, and is the submission's note.
        move(s.editor(), s.task(), TaskStatusCatalog.REVISION, Map.of("productLink", LINK, "notes", "y".repeat(5_000)))
                .andExpect(status().isOk());
        assertEquals(5_000, reload(s.task()).getSubmitNote().length());
    }

    /** A task with no delivery link: no source either (null, not a guessed value). */
    @Test
    void noLinkMeansNoSource() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);
        read(s.admin(), s.task())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.productLinkSource").value(nullValue()))
                .andExpect(jsonPath("$.data.submitNote").value(nullValue()));
    }

    // ============================================================================================ B1: clientApproved

    @Test
    void theListSaysWhenTheClientApproved_forTheEditorAndTheOwner() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        Task approved = s.task();
        markClient(approved, "APPROVED");
        Task awaiting = sentTask(s, "AWAITING");
        Task changes = sentTask(s, "CHANGES");
        Task none = sentTask(s, null);

        for (User reader : new User[]{s.editor(), s.owner()}) {
            ResultActions list = mockMvc.perform(get("/api/v1/workspaces/" + s.workspace().getId() + "/tasks")
                            .header("Authorization", bearer(reader)))
                    .andExpect(status().isOk());
            list.andExpect(jsonPath(item(approved) + ".clientApproved").value(contains(true)))
                    .andExpect(jsonPath(item(approved) + ".clientChangesOpen").value(contains(false)))
                    .andExpect(jsonPath(item(awaiting) + ".clientApproved").value(contains(false)))
                    .andExpect(jsonPath(item(changes) + ".clientApproved").value(contains(false)))
                    .andExpect(jsonPath(item(changes) + ".clientChangesOpen").value(contains(true)))
                    .andExpect(jsonPath(item(none) + ".clientApproved").value(contains(false)))
                    // Still only the derived flags: the raw mark never leaves a list.
                    .andExpect(jsonPath("$.data.content[?(@.clientReview)]").value(empty()));
        }
    }

    // ================================================================================================ fixtures

    private static String item(Task task) {
        return "$.data.content[?(@.id == '" + task.getId() + "')]";
    }

    private Scene scene(String status) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User owner = newUser("owner");
        User admin = newUser("supervisor");
        User editor = newUser("editor");
        User other = newUser("other");
        member(ws, owner, WorkspaceRole.OWNER);
        member(ws, admin, WorkspaceRole.ADMIN);
        member(ws, editor, WorkspaceRole.MEMBER);
        member(ws, other, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder().title("Cut_" + UUID.randomUUID()).workspaceId(ws.getId())
                .profileId(profile.getId()).status(status).kind(TaskKind.MEDIA).assigneeId(editor.getId())
                .assignedById(admin.getId()).deadline(DEADLINE).value(BigDecimal.ZERO).isArchived(false).version(0).build());
        return new Scene(ws, owner, admin, editor, other, task);
    }

    private Task sentTask(Scene s, String clientReview) {
        Task task = taskRepository.save(Task.builder().title("Sent_" + UUID.randomUUID()).workspaceId(s.workspace().getId())
                .profileId(s.task().getProfileId()).status(TaskStatusCatalog.REVIEW_A5).kind(TaskKind.MEDIA)
                .assigneeId(s.editor().getId()).assignedById(s.admin().getId()).deadline(DEADLINE).value(BigDecimal.ZERO)
                .isArchived(false).version(0).build());
        if (clientReview != null) {
            markClient(task, clientReview);
        }
        return task;
    }

    private void markClient(Task task, String clientReview) {
        jdbc.update("UPDATE \"Task\" SET \"clientReview\" = ? WHERE id = ?", clientReview, task.getId());
    }

    private ResultActions read(User user, Task task) throws Exception {
        return mockMvc.perform(get("/api/v1/tasks/" + task.getId()).header("Authorization", bearer(user)));
    }

    private ResultActions move(User user, Task task, String status, Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("status", status);
        body.put("version", reload(task).getVersion());
        return mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/status").with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions assign(User admin, Task task, User assignee) throws Exception {
        return mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/assignee").with(csrf())
                .header("Authorization", bearer(admin)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("assigneeId", assignee.getId(),
                        "version", reload(task).getVersion()))));
    }

    /**
     * A note on the task as it stands, written straight to the row. When the task has an assignee, it becomes a task they
     * claimed from the marketplace a moment ago (so they may still return it).
     */
    private void notedBy(Task task, User author) {
        jdbc.update("UPDATE \"Task\" SET \"submitNote\" = 'Old note', \"submitNoteAt\" = ?, \"submitNoteById\" = ? WHERE id = ?",
                LocalDateTime.now().minusHours(1), author.getId(), task.getId());
        if (reload(task).getAssigneeId() != null) {
            jdbc.update("UPDATE \"Task\" SET \"assigneeId\" = ?, status = ?, \"claimSource\" = 'MARKET', \"claimedAt\" = ? "
                    + "WHERE id = ?", author.getId(), TaskStatusCatalog.ASSIGNED, LocalDateTime.now(), task.getId());
        }
    }

    private void assertNoNote(Task task) {
        Task stored = reload(task);
        assertNull(stored.getSubmitNote());
        assertNull(stored.getSubmitNoteAt());
        assertNull(stored.getSubmitNoteById());
    }

    private ResultActions guided(User user, Task task, String button, Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("version", reload(task).getVersion());
        return mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/" + button).with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private void member(Workspace ws, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
    }
}
