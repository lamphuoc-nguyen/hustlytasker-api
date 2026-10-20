package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.TaskClientNote;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.TaskClientNoteRepository;
import xyz.hustlytasker.review.util.ReviewActivityTypes;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.AutomationSwitchesFixture;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * UX core-flow B2 end to end on Postgres (V101): a client's portal "Request changes" note is kept per time it is saved, with
 * the version the portal showed and the date, survives the next upload, and is read by staff through
 * {@code GET /api/v1/tasks/{taskId}/client-notes} under the task read guard.
 *
 * <p>Covers: A5 with C2 on (moves) and off (stays) — the note is kept either way; a Completed task (only the note is stored,
 * R1/AC17 — and kept); a never-sent task (refused, nothing kept); the next upload and a second round (newest first, the v1
 * note intact); who reads (Owner, Supervisor, the task's Editor) and who does not (another Editor, a stranger, a member of
 * another board — 1125; a Client account's token, a portal token, no token — 401); the V101 back-fill (once, idempotent).
 */
class TaskClientNoteIntegrationTest extends AbstractIntegrationTest {

    private static final String PORTAL = "/api/v1/portal/share/";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 12, 20, 17, 0);
    private static final String V101 = "db/migration/V101__task_client_notes_and_submit_note.sql";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceSettingsRepository workspaceSettingsRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ClientShareLinkRepository clientShareLinkRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewActivityRepository activityRepository;
    @Autowired private TaskClientNoteRepository noteRepository;

    // ============================================================================================ the write (portal)

    @Test
    void requestChangesOnA5_keepsTheNoteWithTheVersionShownAndTheDate_C2On() throws Exception {
        Scene s = scene(true);
        Task task = sentTask(s, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        Cut cut = sendCut(s, task, 1);

        requestChanges(s, task, "The logo is too small").andExpect(status().isOk());

        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(task).getStatus(), "C2 on: A5 moves to A6 (unchanged)");
        List<TaskClientNote> notes = notesOf(s, task);
        assertEquals(1, notes.size());
        TaskClientNote note = notes.get(0);
        assertEquals(TaskClientNote.SOURCE_PORTAL, note.getSource());
        assertEquals("The logo is too small", note.getBody());
        assertEquals(clientName(s), note.getAuthorLabel());
        assertEquals(cut.asset().getId(), note.getAssetId());
        assertEquals(cut.version().getId(), note.getVersionId());
        assertEquals(1, note.getVersionNumber());
        assertNotNull(note.getCreatedAt());
        assertEquals("The logo is too small", reload(task).getClientFeedback(), "Task.clientFeedback is kept (compatibility)");

        notes(s.admin(), task)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(note.getId()))
                .andExpect(jsonPath("$.data[0].source").value("PORTAL"))
                .andExpect(jsonPath("$.data[0].body").value("The logo is too small"))
                .andExpect(jsonPath("$.data[0].authorLabel").value(clientName(s)))
                .andExpect(jsonPath("$.data[0].assetId").value(cut.asset().getId()))
                .andExpect(jsonPath("$.data[0].versionId").value(cut.version().getId()))
                .andExpect(jsonPath("$.data[0].versionNumber").value(1))
                .andExpect(jsonPath("$.data[0].createdAt").isNotEmpty());
    }

    @Test
    void withC2OffTheTaskStays_butTheNoteIsKept() throws Exception {
        Scene s = scene(false);
        Task task = sentTask(s, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        sendCut(s, task, 1);

        requestChanges(s, task, "Swap the music").andExpect(status().isOk());

        Task after = reload(task);
        assertEquals(TaskStatusCatalog.REVIEW_A5, after.getStatus(), "C2 off: no move (unchanged)");
        assertEquals("CHANGES", after.getClientReview());
        List<TaskClientNote> notes = notesOf(s, task);
        assertEquals(1, notes.size());
        assertEquals("Swap the music", notes.get(0).getBody());
        assertEquals(1, notes.get(0).getVersionNumber());
    }

    /** R1/AC17: on a Completed task only the note is stored (status and pay untouched) — and it is kept here too. */
    @Test
    void onACompletedTaskTheNoteIsKept_withTheVersionTheClientSaw() throws Exception {
        Scene s = scene(true);
        Task task = sentTask(s, TaskStatusCatalog.REVIEW_A5, "APPROVED");
        sendCut(s, task, 1);
        // Completed after the cut was ready (the trigger stamps completedAt now): the client saw v1.
        jdbc.update("UPDATE \"Task\" SET status = ?, \"version\" = \"version\" + 1 WHERE id = ?", TaskStatusCatalog.COMPLETED,
                task.getId());

        requestChanges(s, task, "One more tweak please").andExpect(status().isOk());

        assertEquals(TaskStatusCatalog.COMPLETED, reload(task).getStatus(), "R1: a closed task never moves");
        List<TaskClientNote> notes = notesOf(s, task);
        assertEquals(1, notes.size());
        assertEquals("One more tweak please", notes.get(0).getBody());
        assertEquals(1, notes.get(0).getVersionNumber());
    }

    @Test
    void aNeverSentTaskIsRefused_andKeepsNoNote() throws Exception {
        Scene s = scene(true);
        Task task = sentTask(s, TaskStatusCatalog.IN_PROGRESS, null);

        requestChanges(s, task, "Hello?").andExpect(status().is4xxClientError());

        assertTrue(notesOf(s, task).isEmpty());
        notes(s.admin(), task).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
    }

    /** No deliverable on the portal card (a link-only task): the note is kept with no version. */
    @Test
    void aLinkOnlyTaskKeepsTheNoteWithoutAVersion() throws Exception {
        Scene s = scene(true);
        Task task = sentTask(s, TaskStatusCatalog.REVIEW_A5, "AWAITING");

        requestChanges(s, task, "The link does not open").andExpect(status().isOk());

        notes(s.editor(), task)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].versionNumber").value(nullValue()))
                .andExpect(jsonPath("$.data[0].versionId").value(nullValue()))
                .andExpect(jsonPath("$.data[0].assetId").value(nullValue()));
    }

    /** The point of B2: the next upload does not take the note away, and the second round's note comes first. */
    @Test
    void theNoteSurvivesTheNextUpload_andTheNextRoundsNoteComesFirst() throws Exception {
        Scene s = scene(true);
        Task task = sentTask(s, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        Cut v1 = sendCut(s, task, 1);
        requestChanges(s, task, "Round one: shorter intro").andExpect(status().isOk());

        // The editor uploads v2 (the head moves, the client's mark is cleared as V7 does), then it is sent again.
        ReviewVersion v2 = version(s, v1.asset(), 2);
        jdbc.update("UPDATE \"Task\" SET status = ?, \"clientReview\" = 'AWAITING', \"version\" = \"version\" + 1 WHERE id = ?",
                TaskStatusCatalog.REVIEW_A5, task.getId());
        sent(s, task, v1.asset());
        requestChanges(s, task, "Round two: louder voice").andExpect(status().isOk());

        notes(s.editor(), task)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].body").value("Round two: louder voice"))
                .andExpect(jsonPath("$.data[0].versionNumber").value(2))
                .andExpect(jsonPath("$.data[0].versionId").value(v2.getId()))
                .andExpect(jsonPath("$.data[1].body").value("Round one: shorter intro"))
                .andExpect(jsonPath("$.data[1].versionNumber").value(1))
                .andExpect(jsonPath("$.data[1].versionId").value(v1.version().getId()));
    }

    // ============================================================================================ the read guard

    @Test
    void onlyWhoMayReadTheTaskMayReadItsNotes() throws Exception {
        Scene s = scene(true);
        Task task = sentTask(s, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        sendCut(s, task, 1);
        requestChanges(s, task, "Private to the agency").andExpect(status().isOk());

        for (User reader : new User[]{s.owner(), s.admin(), s.editor()}) {
            notes(reader, task).andExpect(status().isOk()).andExpect(jsonPath("$.data[0].body").value("Private to the agency"));
        }
        // Another Editor of the board, a signed-in stranger, a member of another board: the task does not exist for them.
        Scene elsewhere = scene(true);
        for (User outsider : new User[]{s.otherEditor(), newUser("stranger", UserRole.USER), elsewhere.admin()}) {
            notes(outsider, task).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1125));
        }
        // A missing task answers the same.
        mockMvc.perform(get("/api/v1/tasks/" + UUID.randomUUID() + "/client-notes").header("Authorization", bearer(s.admin())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1125));

        // The client never reads them: a Client account's own token (even as a board member), the portal token, none.
        User clientAccount = newUser("client", UserRole.CLIENT);
        member(s.workspace(), clientAccount, WorkspaceRole.MEMBER);
        notes(clientAccount, task).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/client-notes").header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/client-notes").header("X-Guest-Token", s.token()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/client-notes")).andExpect(status().isUnauthorized());
    }

    /** The portal snapshot never carries the notes list (nor the ids the recorder reads from the deliverable lookup). */
    @Test
    void thePortalNeverShowsTheNotesList() throws Exception {
        Scene s = scene(true);
        Task task = sentTask(s, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        Cut cut = sendCut(s, task, 1);
        requestChanges(s, task, "Internal record").andExpect(status().isOk());
        String noteId = notesOf(s, task).get(0).getId();

        String body = mockMvc.perform(get(PORTAL + s.token()).header("X-Forwarded-For", ip()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(body.contains(task.getId()), "the task is on the portal");
        assertTrue(!body.contains(noteId) && !body.contains("clientNotes") && !body.contains("authorLabel"), body);
        assertTrue(!body.contains(cut.asset().getId()) && !body.contains(cut.version().getId()),
                "the ids the deliverable lookup now names stay on the staff side: " + body);
    }

    // ============================================================================================ the V101 back-fill

    @Test
    void theBackfillKeepsAnOldNoteOnce_andSkipsNotesWithoutADate() throws Exception {
        Scene s = scene(true);
        LocalDateTime reviewedAt = LocalDateTime.of(2026, 9, 30, 10, 15);
        Task old = sentTask(s, TaskStatusCatalog.REVISION, "CHANGES");
        jdbc.update("UPDATE \"Task\" SET \"clientFeedback\" = ?, \"clientReviewedAt\" = ? WHERE id = ?",
                "Old note from before V101", reviewedAt, old.getId());
        Task undated = sentTask(s, TaskStatusCatalog.REVISION, "CHANGES");
        jdbc.update("UPDATE \"Task\" SET \"clientFeedback\" = ?, \"clientReviewedAt\" = NULL WHERE id = ?", "No date",
                undated.getId());
        Task blank = sentTask(s, TaskStatusCatalog.REVISION, "CHANGES");
        jdbc.update("UPDATE \"Task\" SET \"clientFeedback\" = ?, \"clientReviewedAt\" = ? WHERE id = ?", "   ", reviewedAt,
                blank.getId());

        // V101 is idempotent: running the whole file again (twice) changes the schema in no way and back-fills once.
        ResourceDatabasePopulator migration = new ResourceDatabasePopulator(new ClassPathResource(V101));
        migration.execute(dataSource);
        migration.execute(dataSource);

        List<TaskClientNote> notes = notesOf(s, old);
        assertEquals(1, notes.size());
        TaskClientNote note = notes.get(0);
        assertEquals("backfill-" + old.getId(), note.getId());
        assertEquals("PORTAL", note.getSource());
        assertEquals("Old note from before V101", note.getBody());
        assertEquals(reviewedAt, note.getCreatedAt());
        assertNull(note.getVersionNumber());
        assertNull(note.getVersionId());
        assertNull(note.getAuthorLabel());
        assertTrue(notesOf(s, undated).isEmpty(), "no date known: stays on Task.clientFeedback only");
        assertTrue(notesOf(s, blank).isEmpty());

        notes(s.editor(), old).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].body").value("Old note from before V101"))
                .andExpect(jsonPath("$.data[0].versionNumber").value(nullValue()));
    }

    // ================================================================================================ fixtures

    private record Scene(Profile profile, Workspace workspace, Integer client, String token, User owner, User admin,
                         User editor, User otherEditor, ReviewFolder folder) {
    }

    private record Cut(ReviewAsset asset, ReviewVersion version) {
    }

    private Scene scene(boolean c2) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        if (c2) {
            AutomationSwitchesFixture.coreOn(workspaceSettingsRepository, ws.getId());
        }
        Integer client = jdbc.queryForObject("INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") "
                + "VALUES (?, ?, 'ACTIVE', now()) RETURNING id", Integer.class, "Brand_" + UUID.randomUUID(), profile.getId());
        String raw = UUID.randomUUID().toString().replace("-", "");
        clientShareLinkRepository.save(ClientShareLink.builder().tokenHash(PortalTokenHasher.hash(raw)).clientId(client)
                .profileId(profile.getId()).canApprove(true).createdAt(LocalDateTime.now()).build());
        User owner = newUser("owner", UserRole.USER);
        User admin = newUser("supervisor", UserRole.USER);
        User editor = newUser("editor", UserRole.USER);
        User other = newUser("other", UserRole.USER);
        member(ws, owner, WorkspaceRole.OWNER);
        member(ws, admin, WorkspaceRole.ADMIN);
        member(ws, editor, WorkspaceRole.MEMBER);
        member(ws, other, WorkspaceRole.MEMBER);
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder().workspaceId(ws.getId()).name("root").path("/")
                .depth(0).systemKey("root:" + UUID.randomUUID()).build());
        return new Scene(profile, ws, client, raw, owner, admin, editor, other, folder);
    }

    private Task sentTask(Scene s, String status, String clientReview) {
        Task task = taskRepository.save(Task.builder().title("T_" + UUID.randomUUID()).status(status).kind(TaskKind.MEDIA)
                .workspaceId(s.workspace().getId()).profileId(s.profile().getId()).clientId(s.client())
                .assigneeId(s.editor().getId()).assignedById(s.admin().getId()).deadline(DEADLINE)
                .value(BigDecimal.ZERO).isArchived(false).build());
        if (clientReview != null) {
            jdbc.update("UPDATE \"Task\" SET \"clientReview\" = ? WHERE id = ?", clientReview, task.getId());
        }
        return reload(task);
    }

    /** A cut of the task at version {@code number}, READY, its head — then sent to the client (what the portal card shows). */
    private Cut sendCut(Scene s, Task task, int number) {
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder().folderId(s.folder().getId())
                .workspaceId(s.workspace().getId()).taskId(task.getId()).name("cut_" + UUID.randomUUID())
                .mediaKind(ReviewMediaKind.VIDEO).createdById(s.editor().getId()).build());
        ReviewVersion version = version(s, asset, number);
        sent(s, task, asset);
        return new Cut(asset, version);
    }

    private ReviewVersion version(Scene s, ReviewAsset asset, int number) {
        ReviewVersion version = versionRepository.saveAndFlush(ReviewVersion.builder().assetId(asset.getId())
                .versionNumber(number).workspaceId(s.workspace().getId()).fileName("v" + number + ".mp4")
                .mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4").sizeBytes(2048L)
                .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(s.editor().getId()).build());
        assetRepository.setCurrentVersion(asset.getId(), version.getId());
        return version;
    }

    /** The send's activity row (one per cut per send), after the head was ready — what makes the card show it. */
    private void sent(Scene s, Task task, ReviewAsset asset) {
        activityRepository.saveAndFlush(ReviewActivity.builder().type(ReviewActivityTypes.TASK_SENT_TO_CLIENT)
                .workspaceId(s.workspace().getId()).taskId(task.getId()).assetId(asset.getId())
                .actorUserId(s.admin().getId()).createdAt(LocalDateTime.now().plusSeconds(1)).build());
    }

    private ResultActions requestChanges(Scene s, Task task, String feedback) throws Exception {
        return mockMvc.perform(post(PORTAL + s.token() + "/tasks/" + task.getId() + "/request-changes")
                .header("X-Forwarded-For", ip())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"feedback\":\"" + feedback + "\"}"));
    }

    private ResultActions notes(User user, Task task) throws Exception {
        return mockMvc.perform(get("/api/v1/tasks/" + task.getId() + "/client-notes").header("Authorization", bearer(user)));
    }

    private List<TaskClientNote> notesOf(Scene s, Task task) {
        return noteRepository.findByWorkspaceIdAndTaskIdOrderByCreatedAtDescIdDesc(s.workspace().getId(), task.getId());
    }

    private String clientName(Scene s) {
        return jdbc.queryForObject("SELECT name FROM \"Client\" WHERE id = ?", String.class, s.client());
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private static String ip() {
        return "203.0.113." + (1 + Math.abs(UUID.randomUUID().hashCode() % 250));
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix, UserRole role) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(role).sessionVersion(0).build());
    }

    private void member(Workspace ws, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
    }
}
