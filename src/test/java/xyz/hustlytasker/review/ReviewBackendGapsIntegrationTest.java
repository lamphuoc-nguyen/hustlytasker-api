package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.ProductLinkSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.review.util.ClientDownloadRule;
import xyz.hustlytasker.tenant.AutomationSwitchesFixture;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * UX core-flow backend gaps on the review side, end to end on Postgres:
 * <ul>
 *   <li><b>B3</b> — a client's comment on the task's client review link ({@code /r/}) tells the task's editor and its
 *       manager, once each, in-app only, whatever T2 is set to; a burst of notes is announced once; a staff-made link's
 *       guest is not the client; the agency's "Client feedback received" row switched off sends nothing; T2's own window
 *       still runs.</li>
 *   <li><b>B6</b> — {@code openFeedbackAllVersions} counts open notes on every live version of every live output (a
 *       trashed version, a trashed output, a resolved or deleted note and a reply never count), while
 *       {@code openFeedbackCount} keeps its meaning (current versions only); the Editor's scope is unchanged.</li>
 *   <li><b>B4r</b> — the send replaces the editor's own delivery link (source EDITOR → REVIEW_LINK) and keeps a manager's
 *       (MANAGER stays), as the staff task payload reports it.</li>
 * </ul>
 */
class ReviewBackendGapsIntegrationTest extends AbstractIntegrationTest {

    private static final String SHARE = "/api/v1/review/share/";
    private static final String CLIENT_BOARD = "CLIENT_BOARD";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceSettingsRepository settingsRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewCommentRepository commentRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private TaskStatusHistoryRepository historyRepository;
    @Autowired private xyz.hustlytasker.review.service.TaskSyncService taskSyncService;
    @Autowired private ClientDownloadRule clientDownloadRule;

    // ======================================================================================= B3: /r/ comments notify staff

    @Test
    void b3_aClientCommentTellsTheEditorAndTheManagerOnce_inAppOnly_withT2Off() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        ShareLink link = clientLink(s, CLIENT_BOARD);
        Guest anna = guest(link, "Anna (Brand)");

        comment(link, anna, s.head().getId(), Map.of("body", "The logo is too small\n  at the end")).andExpect(status().isCreated());

        for (User staff : new User[]{s.editor(), s.manager()}) {
            List<Notification> told = commentNotices(s, staff);
            assertEquals(1, told.size(), "one notice for " + staff.getUsername());
            Notification n = told.get(0);
            assertEquals("Anna (Brand) left a comment", n.getTitle());
            assertEquals("Anna (Brand) commented on v1 of \"" + s.task().getTitle()
                    + "\" on the client review link: \"The logo is too small at the end\"", n.getBody());
            assertEquals(s.task().getId(), n.getTaskId());
            assertNull(n.getActorId(), "the actor is a guest, not a user");
            assertNull(n.getEmailSentAt(), "in-app only: never an email");
            assertFalse(n.isArchived(), "in the inbox");
            // BE-FU (CO-19, D8 "no email"): nor in the person's hourly/daily digest — the digest's own query leaves it out.
            assertTrue(notificationRepository.findUndeliveredForDigest(staff.getId(),
                            org.springframework.data.domain.PageRequest.of(0, 50)).stream()
                    .noneMatch(row -> row.getId().equals(n.getId())), "never picked by the email digest");
        }
        assertTrue(commentNotices(s, s.otherAdmin()).isEmpty(), "a Supervisor who is not the task's manager is not told");
    }

    @Test
    void b3_aBurstIsAnnouncedOnce_aReplyAndAnotherGuestOnTheirOwn_andANewBurstAgain() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        ShareLink link = clientLink(s, CLIENT_BOARD);
        Guest anna = guest(link, "Anna");
        String version = s.head().getId();

        String first = id(comment(link, anna, version, Map.of("body", "Note 1")));
        id(comment(link, anna, version, Map.of("body", "Note 2")));
        id(comment(link, anna, version, Map.of("body", "Note 3")));
        assertEquals(1, commentNotices(s, s.editor()).size(), "three notes in a row: one notice");

        // A staff answer the client replies to: a reply is its own kind — announced, once.
        ReviewComment staffAnswer = commentRepository.saveAndFlush(ReviewComment.builder().versionId(version)
                .body("Bigger by how much?").authorId(s.manager().getId()).internal(false).build());
        comment(link, anna, version, Map.of("body", "About 20%", "parentId", staffAnswer.getId())).andExpect(status().isCreated());
        comment(link, anna, version, Map.of("body", "Maybe 25%", "parentId", staffAnswer.getId())).andExpect(status().isCreated());
        List<Notification> afterReplies = commentNotices(s, s.editor());
        assertEquals(2, afterReplies.size());
        assertTrue(afterReplies.stream().anyMatch(n -> n.getTitle().equals("Anna replied to a comment")
                && n.getBody().startsWith("Anna replied on v1 of ")), afterReplies.toString());

        // Another person on the same link is their own burst.
        Guest ben = guest(link, "Ben");
        comment(link, ben, version, Map.of("body", "Also the colour")).andExpect(status().isCreated());
        assertEquals(3, commentNotices(s, s.editor()).size());

        // Twenty minutes later Anna starts a new burst: announced again.
        jdbc.update("UPDATE \"ReviewComment\" SET \"createdAt\" = ? WHERE \"versionId\" = ? AND \"guestSessionId\" = ?",
                LocalDateTime.now().minusMinutes(20), version, anna.sessionId());
        comment(link, anna, version, Map.of("body", "One more thing")).andExpect(status().isCreated());
        assertEquals(4, commentNotices(s, s.editor()).size());
        assertEquals(4, commentNotices(s, s.manager()).size());
        assertNotNull(first);
    }

    /**
     * BE-REVIEW: removing a member keeps them assigned to their tasks — an editor who left the board is not told what the
     * client wrote (nor is a LOCKED account still on it); the manager still is.
     */
    @Test
    void b3_anEditorWhoLeftTheBoardOrIsLockedIsNotTold_theManagerStillIs() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        jdbc.update("DELETE FROM \"WorkspaceMember\" WHERE \"userId\" = ? AND \"workspaceId\" = ?",
                s.editor().getId(), s.workspace().getId());
        ShareLink link = clientLink(s, CLIENT_BOARD);

        comment(link, guest(link, "Anna"), s.head().getId(), Map.of("body", "Private brand note")).andExpect(status().isCreated());

        assertTrue(commentNotices(s, s.editor()).isEmpty(), "an editor who left the board hears nothing");
        assertEquals(1, commentNotices(s, s.manager()).size());

        Scene locked = scene(TaskStatusCatalog.REVIEW_A5);
        jdbc.update("UPDATE \"User\" SET role = 'LOCKED' WHERE id = ?", locked.editor().getId());
        ShareLink lockedLink = clientLink(locked, CLIENT_BOARD);
        comment(lockedLink, guest(lockedLink, "Ben"), locked.head().getId(), Map.of("body", "Hello"))
                .andExpect(status().isCreated());

        assertTrue(commentNotices(locked, locked.editor()).isEmpty(), "a locked account is not told");
        assertEquals(1, commentNotices(locked, locked.manager()).size());
    }

    /** §7.2 T2 step 6, the same rule: a link a staff member made for someone else — its guest is not the client. */
    @Test
    void b3_aStaffMadeLinksGuestTellsNobody() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        ShareLink directorsLink = clientLink(s, "For the director");
        comment(directorsLink, guest(directorsLink, "Director"), s.head().getId(), Map.of("body", "Looks fine"))
                .andExpect(status().isCreated());

        assertTrue(commentNotices(s, s.editor()).isEmpty());
        assertTrue(commentNotices(s, s.manager()).isEmpty());
    }

    /** VX-E18: the agency's "Client feedback received" row decides — switched off, nothing is written. */
    @Test
    void b3_theAgencyRowSwitchedOffSendsNothing() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        User agencyAdmin = newUser("agency_admin", UserRole.USER);
        profileAccessRepository.save(ProfileAccess.builder().userId(agencyAdmin.getId()).profileId(s.profile().getId())
                .role(ProfileRole.ADMIN).build());
        mockMvc.perform(put("/api/v1/profiles/" + s.profile().getId() + "/notification-defaults").with(csrf())
                        .header("Authorization", bearer(agencyAdmin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"CLIENT_FEEDBACK_RECEIVED\":{\"IN_APP\":false}}"))
                .andExpect(status().isOk());
        ShareLink link = clientLink(s, CLIENT_BOARD);

        comment(link, guest(link, "Anna"), s.head().getId(), Map.of("body", "Muted?")).andExpect(status().isCreated());

        assertTrue(commentNotices(s, s.editor()).isEmpty());
        assertTrue(commentNotices(s, s.manager()).isEmpty());
    }

    /** T2 keeps its own behaviour: with T2 (and C2) on, the page still shows when the notes reach the team (reopensAt). */
    @Test
    void b3_withT2OnTheNoticeGoesOutAtOnce_andT2sWindowStillRuns() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        settingsRepository.saveAndFlush(WorkspaceSettings.builder().workspaceId(s.workspace().getId())
                .reopenAfterClientFeedback(true).moveOnClientChanges(true).build());
        jdbc.update("UPDATE \"WorkspaceSettings\" SET \"reopenAfterClientFeedbackSince\" = ? WHERE \"workspaceId\" = ?",
                LocalDateTime.now().minusHours(3), s.workspace().getId());
        jdbc.update("UPDATE \"Task\" SET \"clientReview\" = 'AWAITING' WHERE id = ?", s.task().getId());
        // Sent two hours ago (the T2 window counts comments after the last send).
        historyRepository.save(TaskStatusHistory.builder().taskId(s.task().getId())
                .fromStatus(TaskStatusCatalog.REVIEW_A2).toStatus(TaskStatusCatalog.REVIEW_A5)
                .changedByUserId(s.manager().getId()).source(TaskStatusHistory.Source.INTERNAL)
                .trigger(TaskStatusHistory.Trigger.GUIDED_BUTTON).actorType(TaskStatusHistory.ActorType.USER)
                .createdAt(LocalDateTime.now().minusHours(2).withNano(0)).build());
        ShareLink link = clientLink(s, CLIENT_BOARD);

        JsonNode created = data(comment(link, guest(link, "Anna"), s.head().getId(), Map.of("body", "Change the font"))
                .andExpect(status().isCreated()).andReturn());

        assertFalse(created.path("reopensAt").isNull() || created.path("reopensAt").isMissingNode(),
                "T2 still promises its reopen: " + created);
        assertEquals(TaskStatusCatalog.REVIEW_A5, taskRepository.findById(s.task().getId()).orElseThrow().getStatus(),
                "nothing moves at once: T2's reopen is 30 minutes later, unchanged");
        assertEquals(1, commentNotices(s, s.editor()).size());
    }

    // ======================================================================================= B6: open feedback, all versions

    @Test
    void b6_openFeedbackAcrossAllVersions_keepsTheCurrentCountsMeaning_andTheEditorsScope() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A4);
        ReviewVersion v1 = s.head();
        note(v1, null, false, false);
        ReviewComment threadOnV1 = note(v1, null, false, false);
        note(v1, threadOnV1.getId(), false, false);   // a reply: not more feedback
        note(v1, null, true, false);                   // resolved
        note(v1, null, false, true);                   // deleted
        ReviewVersion v2 = version(s, s.asset(), 2);   // the head now
        note(v2, null, false, false);
        ReviewVersion v3 = version(s, s.asset(), 3);
        note(v3, null, false, false);
        // v3 goes to the trash: the head falls back to v2 and v3's note stops counting.
        jdbc.update("UPDATE \"ReviewVersion\" SET \"deletedAt\" = now() WHERE id = ?", v3.getId());
        assetRepository.setCurrentVersion(s.asset().getId(), v2.getId());
        // A second output with its own open note; a third, trashed with its notes.
        ReviewAsset second = asset(s);
        ReviewVersion secondHead = version(s, second, 1);
        note(secondHead, null, false, false);
        ReviewAsset trashed = asset(s);
        note(version(s, trashed, 1), null, false, false);
        jdbc.update("UPDATE \"ReviewAsset\" SET \"deletedAt\" = now() WHERE id = ?", trashed.getId());

        String url = "/api/v1/workspaces/" + s.workspace().getId() + "/tasks/media-summary?taskIds=" + s.task().getId();
        String row = "$.data[?(@.taskId == '" + s.task().getId() + "')]";
        for (User reader : new User[]{s.editor(), s.manager()}) {
            mockMvc.perform(get(url).header("Authorization", bearer(reader)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath(row + ".outputCount").value(org.hamcrest.Matchers.contains(2)))
                    // Unchanged meaning: current versions only (v2's 1 + the second output's 1).
                    .andExpect(jsonPath(row + ".openFeedbackCount").value(org.hamcrest.Matchers.contains(2)))
                    // New: v1's 2 + v2's 1 on the first output, 1 on the second.
                    .andExpect(jsonPath(row + ".openFeedbackAllVersions").value(org.hamcrest.Matchers.contains(4)))
                    .andExpect(jsonPath(row + ".outputs[*].openFeedbackAllVersions")
                            .value(org.hamcrest.Matchers.contains(3, 1)))
                    .andExpect(jsonPath(row + ".outputs[*].openFeedbackCount")
                            .value(org.hamcrest.Matchers.contains(1, 1)));
        }
        // Another Editor of the board: the task is not theirs — dropped like a foreign id, counts and all.
        mockMvc.perform(get(url).header("Authorization", bearer(s.otherEditor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ======================================================================================= B4r: the send and the link source

    @Test
    void b4r_theSendReplacesTheEditorsLink_andKeepsTheManagers() throws Exception {
        Scene editors = scene(TaskStatusCatalog.REVIEW_A2);
        jdbc.update("UPDATE \"Task\" SET \"productLink\" = ?, \"productLinkSource\" = 'EDITOR' WHERE id = ?",
                "https://drive.example.com/editor-render", editors.task().getId());
        approveSend(editors).andExpect(status().isOk());
        taskAs(editors.editor(), editors.task())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.productLinkSource").value(ProductLinkSource.REVIEW_LINK.name()))
                .andExpect(jsonPath("$.data.productLink").value(org.hamcrest.Matchers.containsString("/r/")));

        Scene managers = scene(TaskStatusCatalog.REVIEW_A2);
        jdbc.update("UPDATE \"Task\" SET \"productLink\" = ?, \"productLinkSource\" = 'MANAGER' WHERE id = ?",
                "https://frame.example.com/typed-by-manager", managers.task().getId());
        approveSend(managers).andExpect(status().isOk());
        taskAs(managers.manager(), managers.task())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.productLinkSource").value(ProductLinkSource.MANAGER.name()))
                .andExpect(jsonPath("$.data.productLink").value("https://frame.example.com/typed-by-manager"));
    }

    // ======================================================================================= BE-FU (CO-20): the submit note

    /**
     * B4r's submit note is "the note of the latest submission". A manager's feedback-done (A2 → A3) is no submission and
     * keeps it; the editor's Confirm fix done hands the fix in without a note (A3 → A4), so the note, its time and its author
     * are cleared — on the task and in the staff payload.
     */
    @Test
    void co20_confirmFixDoneClearsTheLastNote_aManagersFeedbackDoneKeepsIt() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        noted(s);

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/feedback-done").with(csrf())
                        .header("Authorization", bearer(s.manager())))
                .andExpect(status().isOk());
        Task atA3 = taskRepository.findById(s.task().getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVIEW_A3, atA3.getStatus());
        assertEquals("Colour fixed in the intro", atA3.getSubmitNote(), "feedback-done is no submission");

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/confirm-fix").with(csrf())
                        .header("Authorization", bearer(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A4));
        assertNoNote(s);
        taskAs(s.manager(), s.task())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.submitNote").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.submitNoteAt").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.submitNoteById").value(org.hamcrest.Matchers.nullValue()));
    }

    /** V1 (C1 on): a new cut that moves the task into review is a submission without a note — the last one is cleared. */
    @Test
    void co20_aReadyCutThatMovesTheTaskToReviewClearsTheLastNote() {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS);
        AutomationSwitchesFixture.coreOn(settingsRepository, s.workspace().getId());
        noted(s);
        ReviewVersion v2 = version(s, s.asset(), 2);

        taskSyncService.syncTaskOnVersionReady(s.workspace().getId(), s.asset().getId(), v2.getId(), s.editor().getId());

        assertEquals(TaskStatusCatalog.REVIEW_A2, taskRepository.findById(s.task().getId()).orElseThrow().getStatus());
        assertNoNote(s);
    }

    private void noted(Scene s) {
        jdbc.update("UPDATE \"Task\" SET \"submitNote\" = 'Colour fixed in the intro', \"submitNoteAt\" = ?, "
                + "\"submitNoteById\" = ? WHERE id = ?", LocalDateTime.now().minusHours(1), s.editor().getId(), s.task().getId());
    }

    private void assertNoNote(Scene s) {
        Task stored = taskRepository.findById(s.task().getId()).orElseThrow();
        assertNull(stored.getSubmitNote());
        assertNull(stored.getSubmitNoteAt());
        assertNull(stored.getSubmitNoteById());
    }

    // ======================================================================================= BE-FU (CO-23): /r/ decisions

    /**
     * {@code clientReviewedAt} dates portal decisions only. A portal Request changes (its time T0), then an Approve on the
     * {@code /r/} link in the same round: the mark is APPROVED and carries no time. Before, T0 stayed — the APPROVED banner
     * printed the changes request's date, and ClientDownloadRule read the {@code /r/} mark as a portal approval at T0, so a
     * sibling output ready by then (one the client never approved) was downloadable. Now it stays locked; the cut the client
     * approved on {@code /r/} counts by its own state, as before.
     */
    @Test
    void co23_anRDecisionAfterAPortalOne_dropsThePortalTime_andASiblingCutStaysLocked() {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        LocalDateTime t0 = LocalDateTime.now().minusHours(1).withNano(0);
        jdbc.update("UPDATE \"Task\" SET \"clientReview\" = 'CHANGES', \"clientReviewedAt\" = ? WHERE id = ?",
                t0, s.task().getId());
        ReviewVersion sibling = version(s, asset(s), 1);
        jdbc.update("UPDATE \"ReviewVersion\" SET \"readyAt\" = ? WHERE id = ?", t0.minusHours(1), sibling.getId());
        ReviewVersion siblingRow = versionRepository.findById(sibling.getId()).orElseThrow();
        // The hole this closes: the /r/ mark read with the stale portal time would open the sibling.
        Task staleRead = taskRepository.findById(s.task().getId()).orElseThrow();
        staleRead.setClientReview("APPROVED");
        assertEquals(ClientDownloadRule.Outcome.ALLOWED,
                clientDownloadRule.forTask(s.workspace().getId(), staleRead, siblingRow), "precondition: the old hole");

        assertTrue(taskSyncService.settleTaskOnGuestApproved(s.task().getId(), null, s.asset().getId(), s.head().getId(),
                "co23-approve-" + UUID.randomUUID()));

        Task approved = taskRepository.findById(s.task().getId()).orElseThrow();
        assertEquals("APPROVED", approved.getClientReview());
        assertNull(approved.getClientReviewedAt(), "a /r/ decision carries no portal time");
        assertEquals(ClientDownloadRule.Outcome.NEEDS_APPROVAL,
                clientDownloadRule.forTask(s.workspace().getId(), approved, siblingRow));
    }

    /**
     * The other way round: a portal Approve (T0), then a Request changes on {@code /r/} (C2 off: nothing moves) — the mark
     * is CHANGES with no time, so the CHANGES banner no longer shows the portal's older note dated with the Approve.
     */
    @Test
    void co23_anRRequestChangesAfterAPortalApprove_dropsThePortalTime() {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        jdbc.update("UPDATE \"Task\" SET \"clientReview\" = 'APPROVED', \"clientReviewedAt\" = ? WHERE id = ?",
                LocalDateTime.now().minusHours(1).withNano(0), s.task().getId());

        taskSyncService.syncTaskOnGuestChangesRequested(s.task().getId(), null, s.asset().getId(), s.head().getId(),
                "co23-changes-" + UUID.randomUUID());

        Task changes = taskRepository.findById(s.task().getId()).orElseThrow();
        assertEquals(TaskStatusCatalog.REVIEW_A5, changes.getStatus(), "C2 off: the status stays");
        assertEquals("CHANGES", changes.getClientReview());
        assertNull(changes.getClientReviewedAt());
    }

    /** A /r/ decision that does not change the mark leaves the portal decision (and its time) as it was. */
    @Test
    void co23_theSameMarkAgainKeepsThePortalTime() {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        LocalDateTime t0 = LocalDateTime.now().minusHours(1).withNano(0);
        jdbc.update("UPDATE \"Task\" SET \"clientReview\" = 'APPROVED', \"clientReviewedAt\" = ? WHERE id = ?",
                t0, s.task().getId());

        assertFalse(taskSyncService.settleTaskOnGuestApproved(s.task().getId(), null, s.asset().getId(), s.head().getId(),
                "co23-same-" + UUID.randomUUID()));

        assertEquals(t0, taskRepository.findById(s.task().getId()).orElseThrow().getClientReviewedAt());
    }

    // ================================================================================================ fixtures

    private record Scene(Profile profile, Workspace workspace, User manager, User otherAdmin, User editor, User otherEditor,
                         Task task, ReviewFolder folder, ReviewAsset asset, ReviewVersion head) {
    }

    private record Guest(String token, String sessionId) {
    }

    private Scene scene(String status) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        User manager = newUser("manager", UserRole.USER);
        User otherAdmin = newUser("other_admin", UserRole.USER);
        User editor = newUser("editor", UserRole.USER);
        User otherEditor = newUser("other_editor", UserRole.USER);
        member(ws, manager, WorkspaceRole.ADMIN);
        member(ws, otherAdmin, WorkspaceRole.ADMIN);
        member(ws, editor, WorkspaceRole.MEMBER);
        member(ws, otherEditor, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder().title("Task_" + UUID.randomUUID()).status(status).kind(TaskKind.MEDIA)
                .workspaceId(ws.getId()).profileId(profile.getId()).assigneeId(editor.getId()).managerId(manager.getId())
                .assignedById(manager.getId()).deadline(LocalDateTime.now().plusDays(3).withNano(0)).value(BigDecimal.ZERO)
                .isArchived(false).build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder().workspaceId(ws.getId()).name("root").path("/")
                .depth(0).systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        Scene partial = new Scene(profile, ws, manager, otherAdmin, editor, otherEditor, task, folder, null, null);
        ReviewAsset asset = asset(partial);
        ReviewVersion head = version(partial, asset, 1);
        return new Scene(profile, ws, manager, otherAdmin, editor, otherEditor, task, folder,
                assetRepository.findById(asset.getId()).orElseThrow(), head);
    }

    private ReviewAsset asset(Scene s) {
        return assetRepository.saveAndFlush(ReviewAsset.builder().folderId(s.folder().getId())
                .workspaceId(s.workspace().getId()).taskId(s.task().getId()).name("cut_" + UUID.randomUUID())
                .mediaKind(ReviewMediaKind.VIDEO).createdById(s.editor().getId()).build());
    }

    /** A READY version that becomes the asset's head. */
    private ReviewVersion version(Scene s, ReviewAsset asset, int number) {
        ReviewVersion version = versionRepository.saveAndFlush(ReviewVersion.builder().assetId(asset.getId())
                .versionNumber(number).workspaceId(s.workspace().getId()).fileName("v" + number + ".mp4")
                .mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4").sizeBytes(1024L)
                .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(s.editor().getId()).build());
        assetRepository.setCurrentVersion(asset.getId(), version.getId());
        return version;
    }

    private ReviewComment note(ReviewVersion version, String parentId, boolean resolved, boolean deleted) {
        return commentRepository.saveAndFlush(ReviewComment.builder().versionId(version.getId()).parentId(parentId)
                .body("note " + UUID.randomUUID()).internal(true).authorId(version.getUploaderId())
                .resolvedAt(resolved ? LocalDateTime.now() : null).deletedAt(deleted ? LocalDateTime.now() : null).build());
    }

    /** A live link on the task showing its cut; {@code CLIENT_BOARD} is the task's client link (what Approve & send makes). */
    private ShareLink clientLink(Scene s, String name) {
        ShareLink link = shareLinkRepository.save(ShareLink.builder().slug("s-" + UUID.randomUUID())
                .workspaceId(s.workspace().getId()).taskId(s.task().getId()).name(name).createdById(s.manager().getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true).showAllVersions(false).build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), link.getId(), s.asset().getId());
        return link;
    }

    private Guest guest(ShareLink link, String name) throws Exception {
        String email = "guest-" + UUID.randomUUID() + "@example.com";
        JsonNode created = data(mockMvc.perform(post(SHARE + link.getSlug() + "/identity").with(csrf())
                        .header("X-Forwarded-For", ip()).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "email", email))))
                .andExpect(status().isCreated()).andReturn());
        String sessionId = jdbc.queryForObject("SELECT id FROM \"GuestSession\" WHERE \"shareLinkId\" = ? AND email = ?",
                String.class, link.getId(), email);
        return new Guest(created.path("guestToken").asString(), sessionId);
    }

    private ResultActions comment(ShareLink link, Guest guest, String versionId, Map<String, Object> fields) throws Exception {
        Map<String, Object> body = new HashMap<>(fields);
        body.put("versionId", versionId);
        return mockMvc.perform(post(SHARE + link.getSlug() + "/comments").with(csrf())
                .header("X-Forwarded-For", ip()).header("X-Guest-Token", guest.token())
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)));
    }

    private String id(ResultActions created) throws Exception {
        return data(created.andExpect(status().isCreated()).andReturn()).path("id").asString();
    }

    private List<Notification> commentNotices(Scene s, User user) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()) && s.task().getId().equals(n.getTaskId())
                        && n.getType() == NotificationType.TASK_COMMENT)
                .toList();
    }

    private ResultActions approveSend(Scene s) throws Exception {
        return mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/approve-send").with(csrf())
                .header("Authorization", bearer(s.manager())));
    }

    private ResultActions taskAs(User user, Task task) throws Exception {
        return mockMvc.perform(get("/api/v1/tasks/" + task.getId()).header("Authorization", bearer(user)));
    }

    private JsonNode data(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private static String ip() {
        return "198.51.100." + (1 + Math.abs(UUID.randomUUID().hashCode() % 250));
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
