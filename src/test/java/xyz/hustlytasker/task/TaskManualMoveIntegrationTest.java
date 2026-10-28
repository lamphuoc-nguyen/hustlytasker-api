package xyz.hustlytasker.task;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskDocumentComment;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskDocumentRevision;
import xyz.hustlytasker.task.repository.TaskDocumentCommentRepository;
import xyz.hustlytasker.task.repository.TaskDocumentRevisionRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import xyz.hustlytasker.support.AbstractIntegrationTest;

/**
 * Spec v2 W4 end to end on Postgres — manual status changes (§10), the guided buttons, switch T4 and R1/R6 on every manual
 * path (status menu, drag, bulk; MCP is in {@code McpWriteToolsIntegrationTest}). AC15, AC21, AC40, AC41, AC42.
 */
class TaskManualMoveIntegrationTest extends AbstractIntegrationTest {





    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository historyRepository;
    @Autowired private TaskDocumentCommentRepository documentCommentRepository;
    @Autowired private TaskDocumentRevisionRepository documentRevisionRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private TaskSyncService taskSyncService;
    @Autowired private xyz.hustlytasker.review.repository.ShareLinkRepository shareLinkRepository;

    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 12, 31, 18, 0);
    private static final String LINK = "https://drive.example.com/w4-cut";

    private record Scene(Workspace workspace, User admin, User editor, User otherEditor, Task task) {
    }

    // =================================================================================================== AC15 / AC42

    /** AC15: the client approved (task stays A5, V8) — the editor still cannot complete it; the admin can. */
    @Test
    void ac15_afterTheClientApprovedAnEditorCannotCompleteTheTask_anAdminCan() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        markClient(s.task(), "APPROVED");

        move(s.editor(), s.task(), TaskStatusCatalog.COMPLETED, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1130));
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(s.task()).getStatus());

        move(s.admin(), s.task(), TaskStatusCatalog.COMPLETED, null).andExpect(status().isOk());
        Task done = reload(s.task());
        assertEquals(TaskStatusCatalog.COMPLETED, done.getStatus());
        assertNull(done.getDeadline(), "R3': Hoàn tất clears the deadline");
    }

    /** AC42 (T4 off): Hoàn tất, Đã huỷ, A5, A6, A7 — refused for the editor on their own task, by drag and by menu. */
    @Test
    void ac42_anEditorCannotDragTheirTaskToCompletedCancelledOrTheClientRound() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A4);
        for (String target : List.of(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.CANCELLED, TaskStatusCatalog.REVIEW_A5,
                TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7)) {
            move(s.editor(), s.task(), target, "DRAG")
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(1130));
        }
        // Extended editor permissions covers Approve & send on the review page — never a drag into the client round.
        settings(s, Map.of("extendedEditorPermissions", true));
        move(s.editor(), s.task(), TaskStatusCatalog.REVIEW_A5, "DRAG").andExpect(jsonPath("$.code").value(1130));
        assertEquals(TaskStatusCatalog.REVIEW_A4, reload(s.task()).getStatus());
        assertTrue(historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId()).isEmpty());
    }

    /** AC41 (T4 off): the editor drags their own task Đang thực hiện ↔ A2, recorded as drags in their name. */
    @Test
    void ac41_anEditorDragsTheirTaskBetweenInProgressAndA2() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);
        asset(s, s.task()); // S3B-003: handing in needs something to review

        move(s.editor(), s.task(), TaskStatusCatalog.REVIEW_A2, "DRAG").andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());
        move(s.editor(), s.task(), TaskStatusCatalog.IN_PROGRESS, "DRAG").andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(s.task()).getStatus());

        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId());
        assertEquals(2, rows.size());
        rows.forEach(row -> {
            assertEquals(TaskStatusHistory.Trigger.DRAG, row.getTrigger());
            assertEquals(s.editor().getId(), row.getChangedByUserId());
        });
        // A menu pick (no via) is MANUAL.
        move(s.editor(), s.task(), TaskStatusCatalog.REVIEW_A2, "MENU").andExpect(status().isOk());
        assertEquals(TaskStatusHistory.Trigger.MANUAL, lastRow(s.task()).getTrigger());
        // A2 counts as the editor's submission: the assigning manager is told.
        awaitUntil("manager told about the submission", () -> !noticesFor(s.admin(), "Task submitted for review").isEmpty());
    }

    @Test
    void theEditorRulesHoldOnTheMenuToo_quaHanA3StartFirstAndConfirmFix() throws Exception {
        Scene s = scene(TaskStatusCatalog.OVERDUE);
        move(s.editor(), s.task(), TaskStatusCatalog.IN_PROGRESS, null).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1541));

        Scene a2 = scene(TaskStatusCatalog.REVIEW_A2);
        move(a2.editor(), a2.task(), TaskStatusCatalog.REVIEW_A3, null).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1287));

        Scene a3 = scene(TaskStatusCatalog.REVIEW_A3);
        move(a3.editor(), a3.task(), TaskStatusCatalog.REVIEW_A4, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1543));
        // Nor by a detour: A3 → Đang thực hiện is allowed, but → A4 from there is still Confirm fix done's alone.
        move(a3.editor(), a3.task(), TaskStatusCatalog.IN_PROGRESS, "DRAG").andExpect(status().isOk());
        move(a3.editor(), a3.task(), TaskStatusCatalog.REVIEW_A4, "DRAG").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1543));
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(a3.task()).getStatus());

        Scene notStarted = scene(TaskStatusCatalog.ASSIGNED);
        move(notStarted.editor(), notStarted.task(), TaskStatusCatalog.REVIEW_A2, "DRAG").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1542));
        // Another editor's task does not even exist for them.
        move(notStarted.otherEditor(), notStarted.task(), TaskStatusCatalog.IN_PROGRESS, null).andExpect(status().isNotFound());
    }

    // ======================================================================================================== AC40 (T4)

    /**
     * AC40: T4 on — the editor's drag and menu are refused; Start, Submit and Confirm fix done still work; an admin is not
     * locked; and automation keeps running (a ready cut still moves the task, C1).
     */
    @Test
    void ac40_t4LocksTheEditorsFreeMovesButNotTheGuidedButtonsTheAdminOrTheAutomation() throws Exception {
        Scene s = scene(TaskStatusCatalog.ASSIGNED);
        // C1 too: the ready-cut move below runs under it, and every switch is off by default since V70 (2026-10-04).
        settings(s, Map.of("lockStatusForEditors", true, "moveToReviewWhenReady", true));

        move(s.editor(), s.task(), TaskStatusCatalog.IN_PROGRESS, "DRAG").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1540));
        move(s.editor(), s.task(), TaskStatusCatalog.IN_PROGRESS, "MENU").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1540));
        assertEquals(TaskStatusCatalog.ASSIGNED, reload(s.task()).getStatus());

        // Start …
        guided(s.editor(), s.task(), "start", Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.IN_PROGRESS));
        // … and Submit (by link).
        guided(s.editor(), s.task(), "submit", Map.of("productLink", LINK)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A2));
        assertEquals(LINK, reload(s.task()).getProductLink());

        // Confirm fix done on the review page (a cut's notes live there) — the admin closed a feedback round first.
        Asset cut = asset(s, s.task());
        mockMvc.perform(post("/api/v1/review/assets/" + cut.asset().getId() + "/feedback-done").with(csrf())
                        .header("Authorization", bearer(s.admin())))
                .andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A3, reload(s.task()).getStatus());
        mockMvc.perform(post("/api/v1/review/assets/" + cut.asset().getId() + "/confirm-fix").with(csrf())
                        .header("Authorization", bearer(s.editor())))
                .andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A4, reload(s.task()).getStatus());

        // The admin is not locked.
        move(s.admin(), s.task(), TaskStatusCatalog.IN_PROGRESS, "DRAG").andExpect(status().isOk());

        // Automation keeps running: a ready cut moves Đang thực hiện → A2 (V1 under C1), T4 or not.
        taskSyncService.syncTaskOnVersionReady(s.workspace().getId(), cut.asset().getId(), cut.version().getId(), s.editor().getId());
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());
        assertEquals(TaskStatusHistory.Trigger.VIDEO_READY, lastRow(s.task()).getTrigger());

        // Every guided step is on the record as a guided button, in the editor's name.
        List<TaskStatusHistory> guidedRows = historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId()).stream()
                .filter(r -> r.getTrigger() == TaskStatusHistory.Trigger.GUIDED_BUTTON
                        && s.editor().getId().equals(r.getChangedByUserId()))
                .toList();
        assertEquals(List.of(TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A4),
                guidedRows.stream().map(TaskStatusHistory::getToStatus).toList());
    }

    // ============================================================================================ S3B-003: a hand-in needs work

    /** The status menu, a drag and the Submit button ask the same thing of the task's editor: a link, or work to review. */
    @Test
    void s3b003_theEditorCannotHandInATaskWithNothingToReview_byMenuDragOrButton() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);
        // Raw footage and the delivery folder are the task's own folders, never the editor's submission.
        Task t = reload(s.task());
        t.setFileLink("https://drive.example.com/delivery-folder");
        t.setResources(xyz.hustlytasker.task.util.TaskResourceFormat.packResources(
                new xyz.hustlytasker.task.util.TaskResourceFormat.ResourceLinks("https://drive.example.com/raw", null, null)));
        taskRepository.save(t);

        move(s.editor(), s.task(), TaskStatusCatalog.REVIEW_A2, "MENU").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1549));
        move(s.editor(), s.task(), TaskStatusCatalog.REVIEW_A2, "DRAG").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1549));
        guided(s.editor(), s.task(), "submit", Map.of()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1549));
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(s.task()).getStatus());
        assertTrue(historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId()).isEmpty(), "nothing was written");
        // T4 never lets the guided button skip it either.
        settings(s, Map.of("lockStatusForEditors", true));
        guided(s.editor(), s.task(), "submit", Map.of()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1549));
    }

    @Test
    void s3b003_aDeliveryLinkOrAnUploadedCutIsASubmission() throws Exception {
        // The link the move itself carries.
        Scene byLink = scene(TaskStatusCatalog.IN_PROGRESS);
        mockMvc.perform(patch("/api/v1/tasks/" + byLink.task().getId() + "/status").with(csrf())
                        .header("Authorization", bearer(byLink.editor())).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("status", TaskStatusCatalog.REVIEW_A2, "version", reload(byLink.task()).getVersion(),
                                "productLink", LINK))))
                .andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(byLink.task()).getStatus());

        // A link the task already has (a manager typed it earlier).
        Scene known = scene(TaskStatusCatalog.IN_PROGRESS);
        Task withLink = reload(known.task());
        withLink.setProductLink(LINK);
        taskRepository.save(withLink);
        move(known.editor(), known.task(), TaskStatusCatalog.REVIEW_A2, "MENU").andExpect(status().isOk());

        // A cut whose upload finished; the Submit button needs no link then.
        Scene byCut = scene(TaskStatusCatalog.IN_PROGRESS);
        asset(byCut, byCut.task());
        guided(byCut.editor(), byCut.task(), "submit", Map.of()).andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(byCut.task()).getStatus());

        // A link that is not a web address is nothing.
        Scene junk = scene(TaskStatusCatalog.IN_PROGRESS);
        mockMvc.perform(patch("/api/v1/tasks/" + junk.task().getId() + "/status").with(csrf())
                        .header("Authorization", bearer(junk.editor())).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("status", TaskStatusCatalog.REVIEW_A2, "version", reload(junk.task()).getVersion(),
                                "productLink", "not a link"))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1549));
    }

    @Test
    void s3b003_anUploadThatFailedOrIsStillGoingUpIsNotWorkToReview() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);
        Asset cut = asset(s, s.task());
        ReviewVersion version = cut.version();
        version.setPipelineStatus(ReviewPipelineStatus.FAILED);
        versionRepository.save(version);
        move(s.editor(), s.task(), TaskStatusCatalog.REVIEW_A2, "MENU").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1549));
        version.setPipelineStatus(ReviewPipelineStatus.UPLOADING);
        versionRepository.save(version);
        move(s.editor(), s.task(), TaskStatusCatalog.REVIEW_A2, "MENU").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1549));
        version.setPipelineStatus(ReviewPipelineStatus.PROCESSING);
        versionRepository.save(version);
        move(s.editor(), s.task(), TaskStatusCatalog.REVIEW_A2, "MENU").andExpect(status().isOk());
    }

    @Test
    void s3b003_aDocumentIsHandedInWithAFrozenRevision_notAVideo() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS, TaskKind.DOCUMENT);
        move(s.editor(), s.task(), TaskStatusCatalog.REVIEW_A2, "MENU").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1549));
        guided(s.editor(), s.task(), "submit", Map.of()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1549));
        documentRevisionRepository.save(TaskDocumentRevision.builder().workspaceId(s.workspace().getId())
                .taskId(s.task().getId()).number(1).html("<p>Brief</p>").createdById(s.editor().getId())
                .createdAt(LocalDateTime.now()).build());
        guided(s.editor(), s.task(), "submit", Map.of()).andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());
    }

    @Test
    void s3b003_aManagerStillPlacesATaskInReviewFreely() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);
        move(s.admin(), s.task(), TaskStatusCatalog.REVIEW_A2, "DRAG").andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());
    }

    // ============================================================================================ guided Start / Submit

    @Test
    void startIsTheEditorsButtonFromNhanTask_andTellsTheManagerOnce() throws Exception {
        Scene s = scene(TaskStatusCatalog.ASSIGNED);

        guided(s.admin(), s.task(), "start", Map.of()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1129));
        guided(s.otherEditor(), s.task(), "start", Map.of()).andExpect(status().isNotFound());
        guided(s.editor(), s.task(), "start", Map.of()).andExpect(status().isOk());

        Task started = reload(s.task());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, started.getStatus());
        assertEquals(DEADLINE, started.getDeadline(), "R3': the deadline stays");
        TaskStatusHistory row = lastRow(s.task());
        assertEquals(TaskStatusHistory.Trigger.GUIDED_BUTTON, row.getTrigger());
        assertEquals(TaskStatusCatalog.ASSIGNED, row.getFromStatus());
        awaitUntil("manager told the editor started", () -> noticesFor(s.admin(), "Editor started the task").size() == 1);
        assertTrue(noticesFor(s.editor(), "Editor started the task").isEmpty(), "never the actor");

        asset(s, s.task()); // S3B-003: the stale-version check below needs a task that holds something to hand in
        // A second press (double click, retry) is not a second move (Start gate contract 2026-10-28): it answers the task as
        // it is now, In progress, and writes no second history row.
        String rowBefore = lastRow(s.task()).getId();
        guided(s.editor(), s.task(), "start", Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.IN_PROGRESS));
        assertEquals(rowBefore, lastRow(s.task()).getId(), "no second history row");
        // A stale version loses the race (R7).
        mockMvc.perform(post("/api/v1/tasks/" + s.task().getId() + "/submit").with(csrf()).header("Authorization", bearer(s.editor()))
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("version", 0))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1128));
    }

    @Test
    void submitIsRefusedBeforeStartAndWhileOverdue_andAcceptsOnlyAWebLink() throws Exception {
        Scene notStarted = scene(TaskStatusCatalog.ASSIGNED);
        guided(notStarted.editor(), notStarted.task(), "submit", Map.of()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1542));

        Scene overdue = scene(TaskStatusCatalog.OVERDUE);
        guided(overdue.editor(), overdue.task(), "submit", Map.of()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1541));

        Scene inProgress = scene(TaskStatusCatalog.IN_PROGRESS);
        guided(inProgress.editor(), inProgress.task(), "submit", Map.of("productLink", "javascript:alert(1)"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1509));
        guided(inProgress.editor(), inProgress.task(), "submit", Map.of("productLink", LINK, "notes", "v2 xong"))
                .andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(inProgress.task()).getStatus());
        awaitUntil("manager sees the submitted link", () -> noticesFor(inProgress.admin(), "Task submitted for review").stream()
                .anyMatch(n -> n.getBody().contains(LINK) && n.getBody().contains("v2 xong")));
    }

    @Test
    void confirmFixDoneOnADocumentTask_movesA3ToA4ResolvesTheRemarksAndEmailsTheManager() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A3, TaskKind.DOCUMENT);
        TaskDocumentComment remark = documentCommentRepository.save(TaskDocumentComment.builder()
                .workspaceId(s.workspace().getId()).taskId(s.task().getId()).authorId(s.admin().getId())
                .kind(TaskDocumentComment.COMMENT).revision(0).status(TaskDocumentComment.OPEN).body("Đổi câu mở đầu")
                .createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build());

        settings(s, Map.of("lockStatusForEditors", true));
        guided(s.editor(), s.task(), "confirm-fix", Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A4));

        assertEquals(TaskDocumentComment.RESOLVED, documentCommentRepository.findById(remark.getId()).orElseThrow().getStatus());
        awaitUntil("manager told the fix is in", () -> noticesFor(s.admin(), "Internal feedback fixed").size() == 1);

        // A video task confirms on the review page, where its cut's notes are.
        Scene video = scene(TaskStatusCatalog.REVIEW_A3);
        guided(video.editor(), video.task(), "confirm-fix", Map.of()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1385));
    }

    // =================================================================================================== AC21 + admins

    /** AC21: a cancelled (archived) task — closing a feedback round or sending to the client is refused, on every path. */
    @Test
    void ac21_aCancelledTaskRefusesFeedbackDoneAndSendToClient() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        Asset cut = asset(s, s.task());
        move(s.admin(), s.task(), TaskStatusCatalog.CANCELLED, null).andExpect(status().isOk());

        move(s.admin(), s.task(), TaskStatusCatalog.REVIEW_A3, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1531));
        move(s.admin(), s.task(), TaskStatusCatalog.REVIEW_A5, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1531));
        mockMvc.perform(post("/api/v1/review/assets/" + cut.asset().getId() + "/feedback-done").with(csrf())
                        .header("Authorization", bearer(s.admin())))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(post("/api/v1/review/assets/" + cut.asset().getId() + "/approve-send").with(csrf())
                        .header("Authorization", bearer(s.admin())))
                .andExpect(status().is4xxClientError());
        assertEquals(TaskStatusCatalog.CANCELLED, reload(s.task()).getStatus());
    }

    /**
     * W3-A (item 4): an admin's move into A5 is a SEND (§9.4) — refused with 1562 while no cut has finished processing (a
     * status alone shows the client nothing), on the menu, a drag and the bulk bar alike. The send itself is pinned by
     * ClientSendIntegrationTest. A6/A7 keep W4's rule: by hand only on a task whose client link is live right now.
     */
    @Test
    void anAdminMovesIntoTheClientRoundOnlyWithSomethingToSendOrALiveLink_onEveryManualPath() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A4);
        move(s.admin(), s.task(), TaskStatusCatalog.REVIEW_A5, "DRAG").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1562));
        bulk(s, TaskStatusCatalog.REVIEW_A5, s.task())
                .andExpect(jsonPath("$.data.succeeded").value(0))
                .andExpect(jsonPath("$.data.results[0].code").value(1562));
        // A live link alone does not make an A5 move: there is still nothing to put on it.
        clientLink(s, LocalDateTime.now().plusDays(3));
        move(s.admin(), s.task(), TaskStatusCatalog.REVIEW_A5, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1562));
        assertEquals(TaskStatusCatalog.REVIEW_A4, reload(s.task()).getStatus());

        Scene t = scene(TaskStatusCatalog.REVIEW_A5);
        move(t.admin(), t.task(), TaskStatusCatalog.REVIEW_A6, "DRAG").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1544));
        bulk(t, TaskStatusCatalog.REVIEW_A7, t.task())
                .andExpect(jsonPath("$.data.succeeded").value(0))
                .andExpect(jsonPath("$.data.results[0].code").value(1544));

        // The "sent" mark alone is not a live link: the admin revoked the link on the Storage page (the mark stays,
        // only V7 clears it) — still refused. Same for a link that expired.
        markClient(t.task(), "AWAITING");
        xyz.hustlytasker.review.entity.ShareLink link = clientLink(t, null);
        shareLinkRepository.setRevoked(link.getId(), LocalDateTime.now(), LocalDateTime.now());
        move(t.admin(), t.task(), TaskStatusCatalog.REVIEW_A6, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1544));
        xyz.hustlytasker.review.entity.ShareLink expired = clientLink(t, LocalDateTime.now().minusMinutes(5));
        move(t.admin(), t.task(), TaskStatusCatalog.REVIEW_A6, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1544));
        shareLinkRepository.delete(expired);

        // The link is live (sent before): the admin's move into the client's round stands.
        clientLink(t, LocalDateTime.now().plusDays(3));
        move(t.admin(), t.task(), TaskStatusCatalog.REVIEW_A6, null).andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(t.task()).getStatus());
    }

    @Test
    void r1_aClosedTaskIsNotReopenedInBulk_onlyByTheAdminOnTheTaskItself() throws Exception {
        Scene s = scene(TaskStatusCatalog.COMPLETED);

        bulk(s, TaskStatusCatalog.IN_PROGRESS, s.task())
                .andExpect(jsonPath("$.data.succeeded").value(0))
                .andExpect(jsonPath("$.data.results[0].code").value(1545));
        assertEquals(TaskStatusCatalog.COMPLETED, reload(s.task()).getStatus());

        move(s.admin(), s.task(), TaskStatusCatalog.IN_PROGRESS, null).andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(s.task()).getStatus());
        // Closing in bulk is not a reopen.
        bulk(s, TaskStatusCatalog.CANCELLED, s.task()).andExpect(jsonPath("$.data.succeeded").value(1));
        // Đã huỷ → Hoàn tất is: it un-archives the task and counts it as completed pay (R1).
        bulk(s, TaskStatusCatalog.COMPLETED, s.task())
                .andExpect(jsonPath("$.data.succeeded").value(0))
                .andExpect(jsonPath("$.data.results[0].code").value(1545));
        assertEquals(TaskStatusCatalog.CANCELLED, reload(s.task()).getStatus());
        assertTrue(reload(s.task()).getIsArchived());
    }

    /**
     * R1/R6: assigning (→ Nhận task) or unassigning (→ Đang đợi giao, editor and deadline gone) a Hoàn tất task reopens
     * payroll-counted work as a side effect — refused on the single path and in bulk (MCP: McpWriteToolsIntegrationTest).
     */
    @Test
    void r1_aCompletedTaskIsNeitherReassignedNorUnassigned_singleOrBulk() throws Exception {
        Scene s = scene(TaskStatusCatalog.COMPLETED);

        mockMvc.perform(patch("/api/v1/tasks/" + s.task().getId() + "/assignee").with(csrf())
                        .header("Authorization", bearer(s.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("assigneeId", s.otherEditor().getId(), "version", reload(s.task()).getVersion()))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1548));
        mockMvc.perform(post("/api/v1/workspaces/" + s.workspace().getId() + "/tasks/bulk/assign").with(csrf())
                        .header("Authorization", bearer(s.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("items", List.of(Map.of("taskId", s.task().getId(),
                                "version", reload(s.task()).getVersion()))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(0))
                .andExpect(jsonPath("$.data.results[0].code").value(1548));

        Task after = reload(s.task());
        assertEquals(TaskStatusCatalog.COMPLETED, after.getStatus());
        assertEquals(s.editor().getId(), after.getAssigneeId(), "the paid editor stays on the completed work");
    }

    // ================================================================================================ G4 (QA VQ-31/32)

    /**
     * Spec v2 G4 + §4 + R3'/R4 (QA VQ-32): an admin's "Đang đợi giao" from the status menu returns the task to the queue —
     * editor, assigner and deadline gone in one write, one history row in the admin's name, the editor told — instead of
     * being written back as "Nhận task" with the editor kept. The bulk bar does the same; an editor's pick still follows
     * the assignee (C4).
     */
    @Test
    void g4_anAdminsWaitingToAssignReturnsTheTaskToTheQueue_menuAndBulk_VQ32() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);

        move(s.admin(), s.task(), TaskStatusCatalog.WAITING_FOR_ASSIGN, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.WAITING_FOR_ASSIGN));
        Task queued = reload(s.task());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, queued.getStatus());
        assertNull(queued.getAssigneeId(), "G4: the editor is taken off");
        assertNull(queued.getAssignedById());
        assertNull(queued.getDeadline(), "R3': the queue carries no deadline");
        TaskStatusHistory row = lastRow(s.task());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, row.getFromStatus());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, row.getToStatus());
        assertEquals(TaskStatusHistory.Trigger.MANUAL, row.getTrigger());
        assertEquals(s.admin().getId(), row.getChangedByUserId());
        awaitUntil("the editor hears they were taken off", () -> !noticesFor(s.editor(), "Task unassigned").isEmpty());

        // The bulk bar: the same return for every selected task.
        Scene b = scene(TaskStatusCatalog.REVIEW_A2);
        bulk(b, TaskStatusCatalog.WAITING_FOR_ASSIGN, b.task()).andExpect(jsonPath("$.data.succeeded").value(1));
        Task bulkQueued = reload(b.task());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, bulkQueued.getStatus());
        assertNull(bulkQueued.getAssigneeId());
        assertNull(bulkQueued.getDeadline());

        // An editor's pick of the queue on their own task still follows the assignee (C4): Nhận task, editor and deadline kept.
        Scene e = scene(TaskStatusCatalog.IN_PROGRESS);
        move(e.editor(), e.task(), TaskStatusCatalog.WAITING_FOR_ASSIGN, null).andExpect(status().isOk());
        Task kept = reload(e.task());
        assertEquals(TaskStatusCatalog.ASSIGNED, kept.getStatus());
        assertEquals(e.editor().getId(), kept.getAssigneeId());
        assertEquals(DEADLINE, kept.getDeadline());
    }

    /** G4 on a closed task: refused like Unassign (restore / reopen first) — the paid or restorable editor stays. */
    @Test
    void g4_aClosedTaskIsNotReturnedToTheQueue_restoreOrReopenFirst() throws Exception {
        Scene done = scene(TaskStatusCatalog.COMPLETED);
        move(done.admin(), done.task(), TaskStatusCatalog.WAITING_FOR_ASSIGN, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1548));
        assertEquals(done.editor().getId(), reload(done.task()).getAssigneeId());
        assertEquals(TaskStatusCatalog.COMPLETED, reload(done.task()).getStatus());

        Scene cancelled = scene(TaskStatusCatalog.CANCELLED);
        move(cancelled.admin(), cancelled.task(), TaskStatusCatalog.WAITING_FOR_ASSIGN, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1531));
        Task stillCancelled = reload(cancelled.task());
        assertEquals(TaskStatusCatalog.CANCELLED, stillCancelled.getStatus());
        assertEquals(cancelled.editor().getId(), stillCancelled.getAssigneeId(), "§4: kept for the restore");
    }

    /**
     * QA VQ-31 (R3'): a working task whose editor is gone (assigneeId ON DELETE SET NULL leaves it In progress, nobody on
     * it) goes back to the queue without that editor's deadline; a task already in the queue keeps its marketplace deadline.
     */
    @Test
    void r3prime_anOrphanedTaskPutBackInTheQueueDropsItsDeadline_aQueuedOneKeepsIt_VQ31() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);
        Task orphan = reload(s.task());
        orphan.setAssigneeId(null);
        taskRepository.saveAndFlush(orphan);

        move(s.admin(), s.task(), TaskStatusCatalog.WAITING_FOR_ASSIGN, null).andExpect(status().isOk());
        Task queued = reload(s.task());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, queued.getStatus());
        assertNull(queued.getDeadline(), "R3': back in the queue, no deadline");

        Scene q = scene(TaskStatusCatalog.WAITING_FOR_ASSIGN);
        Task marketplace = reload(q.task());
        marketplace.setAssigneeId(null);
        taskRepository.saveAndFlush(marketplace);
        move(q.admin(), q.task(), TaskStatusCatalog.WAITING_FOR_ASSIGN, null).andExpect(status().isOk());
        assertEquals(DEADLINE, reload(q.task()).getDeadline(), "staying in the queue keeps the marketplace deadline");
    }

    // ============================================================================================================ helpers

    private record Asset(ReviewAsset asset, ReviewVersion version) {
    }

    private Scene scene(String status) {
        return scene(status, TaskKind.MEDIA);
    }

    private Scene scene(String status, TaskKind kind) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = newUser("admin");
        User editor = newUser("editor");
        User other = newUser("other");
        member(ws, admin, WorkspaceRole.ADMIN);
        member(ws, editor, WorkspaceRole.MEMBER);
        member(ws, other, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder().title("Cut_" + UUID.randomUUID()).workspaceId(ws.getId())
                .profileId(profile.getId()).status(status).kind(kind).assigneeId(editor.getId()).assignedById(admin.getId())
                .deadline(DEADLINE).value(BigDecimal.ZERO).isArchived(TaskStatusCatalog.CANCELLED_ANY.contains(status))
                .version(0).build());
        return new Scene(ws, admin, editor, other, task);
    }

    /** A cut of the task on the review page: a folder, the asset, and a READY head version. */
    private Asset asset(Scene s, Task task) {
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder().workspaceId(s.workspace().getId()).name("root")
                .path("/").depth(0).systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder().folderId(folder.getId())
                .workspaceId(s.workspace().getId()).taskId(task.getId()).name("cut_" + UUID.randomUUID())
                .mediaKind(ReviewMediaKind.VIDEO).createdById(s.editor().getId()).build());
        ReviewVersion version = versionRepository.save(ReviewVersion.builder().assetId(asset.getId()).versionNumber(1)
                .workspaceId(s.workspace().getId()).fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4").sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW).uploaderId(s.editor().getId()).build());
        ReviewAsset fresh = assetRepository.findById(asset.getId()).orElseThrow();
        fresh.setCurrentVersionId(version.getId());
        return new Asset(assetRepository.save(fresh), version);
    }

    private ResultActions move(User user, Task task, String status, String via) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("status", status);
        body.put("version", reload(task).getVersion());
        if (via != null) {
            body.put("via", via);
        }
        return mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/status").with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }

    private ResultActions guided(User user, Task task, String button, Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("version", reload(task).getVersion());
        return mockMvc.perform(post("/api/v1/tasks/" + task.getId() + "/" + button).with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }

    private ResultActions bulk(Scene s, String status, Task task) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + s.workspace().getId() + "/tasks/bulk/status").with(csrf())
                        .header("Authorization", bearer(s.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("status", status,
                                "items", List.of(Map.of("taskId", task.getId(), "version", reload(task).getVersion()))))))
                .andExpect(status().isOk());
    }

    private void settings(Scene s, Map<String, Object> patch) throws Exception {
        mockMvc.perform(patch("/api/v1/workspaces/" + s.workspace().getId() + "/settings").with(csrf())
                        .header("Authorization", bearer(s.admin())).contentType(MediaType.APPLICATION_JSON).content(json(patch)))
                .andExpect(status().isOk());
    }

    /** The task's client link (CLIENT_BOARD), as approve & send creates it; {@code expiresAt} null = never expires. */
    private xyz.hustlytasker.review.entity.ShareLink clientLink(Scene s, LocalDateTime expiresAt) {
        return shareLinkRepository.save(xyz.hustlytasker.review.entity.ShareLink.builder()
                .slug(UUID.randomUUID().toString()).workspaceId(s.workspace().getId()).taskId(s.task().getId())
                .name("CLIENT_BOARD").createdById(s.admin().getId()).expiresAt(expiresAt).build());
    }

    /** The "sent to the client" mark that approve & send leaves (and V7 clears) — NOT what the guard asks (the link is). */
    private void markClient(Task task, String clientReview) {
        Task fresh = reload(task);
        taskRepository.settleGuestClientReview(fresh.getId(), clientReview, TaskStatusCatalog.TERMINAL);
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private TaskStatusHistory lastRow(Task task) {
        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        return rows.get(rows.size() - 1);
    }

    private List<Notification> noticesFor(User user, String title) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()) && title.equals(n.getTitle()))
                .toList();
    }

    /** Notices are written after commit, each in its own transaction — wait a little rather than race it. */
    private void awaitUntil(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("timed out waiting for: " + what);
            }
            Thread.sleep(50);
        }
    }

    private String json(Object body) throws Exception {
        return objectMapper.writeValueAsString(body);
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
