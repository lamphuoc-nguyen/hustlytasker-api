package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.scheduler.ClientFeedbackReopenJob;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * VX-E06 "Media &amp; workflow" automations against real Postgres: a parent goes to the client once every output is
 * approved (and only by someone who may send), quiet client comments reopen a task after the delay, and a revised cut
 * that finished processing submits itself — each only when its workspace rule is on, each leaving a history row that
 * says which rule moved the task.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewAutomationIntegrationTest {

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
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceSettingsRepository settingsRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository historyRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private TaskSyncService taskSyncService;
    @Autowired private ClientFeedbackReopenJob reopenJob;

    // ---- fixtures ----

    private Workspace newWorkspace(boolean advance, boolean reopen, boolean autoSubmit) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        // C1-C3 on as well: these flows were written against them, and every switch is off by default since V70 (owner
        // decision 2026-10-04) — T2 in particular acts only while C2 is on.
        settingsRepository.save(WorkspaceSettings.builder().workspaceId(ws.getId())
                .moveToReviewWhenReady(true).moveOnClientChanges(true).markOverdueAndRemind(true)
                .advanceParentOnOutputsApproved(advance).reopenAfterClientFeedback(reopen).autoSubmitRevisedVersions(autoSubmit)
                .build());
        return ws;
    }

    private User member(Workspace ws, WorkspaceRole role) {
        String username = "u_" + UUID.randomUUID();
        User user = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        return user;
    }

    private String auth(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private Task task(Workspace ws, User assignee, String status, TaskKind kind) {
        return taskRepository.save(Task.builder().title("Task_" + UUID.randomUUID()).status(status).kind(kind)
                .workspaceId(ws.getId()).assigneeId(assignee.getId()).value(BigDecimal.ZERO).build());
    }

    private ReviewFolder folder(Workspace ws, Task task) {
        return folderRepository.save(ReviewFolder.builder().workspaceId(ws.getId()).name("root").path("/").depth(0)
                .systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
    }

    /**
     * A reviewer who may not send: a MEMBER who is not the task's editor but works on the same project (the task's folder
     * sits under a project folder tagged with a task of theirs), so they see — and may decide on — its outputs.
     */
    private User reviewerOn(Workspace ws, ReviewFolder folder) {
        User reviewer = member(ws, WorkspaceRole.MEMBER);
        Task theirs = task(ws, reviewer, TaskStatusCatalog.IN_PROGRESS, TaskKind.MEDIA);
        ReviewFolder project = folderRepository.save(ReviewFolder.builder().workspaceId(ws.getId()).name("project")
                .path("/").depth(0).systemKey("project:" + UUID.randomUUID()).taskId(theirs.getId()).build());
        jdbcTemplate.update("UPDATE \"ReviewFolder\" SET \"parentId\" = ? WHERE id = ?", project.getId(), folder.getId());
        return reviewer;
    }

    /** An output with a READY head version. */
    private ReviewAsset output(Workspace ws, ReviewFolder folder, Task task, User uploader) {
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder().folderId(folder.getId()).workspaceId(ws.getId())
                .taskId(task.getId()).name("out_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(uploader.getId()).build());
        ReviewVersion head = versionRepository.save(ReviewVersion.builder().assetId(asset.getId()).versionNumber(1)
                .workspaceId(ws.getId()).fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(uploader.getId()).build());
        asset.setCurrentVersionId(head.getId());
        return assetRepository.save(asset);
    }

    private org.springframework.test.web.servlet.ResultActions decide(User user, ReviewAsset asset, String statusId)
            throws Exception {
        java.util.Map<String, Object> body = new java.util.HashMap<>();
        body.put("statusId", statusId);
        return mockMvc.perform(put("/api/v1/review/assets/" + asset.getId() + "/status").with(csrf())
                .header("Authorization", auth(user)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private TaskStatusHistory lastHistory(Task task) {
        List<TaskStatusHistory> all = historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        return all.get(all.size() - 1);
    }

    private void awaitUntil(String what, java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Not within 15s: " + what);
    }

    // ---- the settings themselves ----

    @Test
    void theRulesAreSavedOneByOneAndOnlyByAnAdmin() throws Exception {
        Workspace ws = newWorkspace(false, false, false);
        User admin = member(ws, WorkspaceRole.ADMIN);
        User editor = member(ws, WorkspaceRole.MEMBER);
        String url = "/api/v1/workspaces/" + ws.getId() + "/settings";

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(url).with(csrf())
                        .header("Authorization", auth(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reopenAfterClientFeedback\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reopenAfterClientFeedback").value(true))
                .andExpect(jsonPath("$.data.advanceParentOnOutputsApproved").value(false))
                .andExpect(jsonPath("$.data.autoSubmitRevisedVersions").value(false))
                .andExpect(jsonPath("$.data.supervisorReviewEveryRound").value(true));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(url).with(csrf())
                        .header("Authorization", auth(editor)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"autoSubmitRevisedVersions\":true}"))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url)
                        .header("Authorization", auth(editor)))
                .andExpect(jsonPath("$.data.reopenAfterClientFeedback").value(true))
                .andExpect(jsonPath("$.data.autoSubmitRevisedVersions").value(false));
    }

    // ---- 1. advance parent after all outputs approved ----

    @Test
    void aParentGoesToTheClientWhenItsLastOutputIsApprovedBySomeoneWhoMaySend() throws Exception {
        Workspace ws = newWorkspace(true, false, false);
        User admin = member(ws, WorkspaceRole.ADMIN);
        User editor = member(ws, WorkspaceRole.MEMBER);
        Task parent = task(ws, editor, TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT);
        ReviewFolder folder = folder(ws, parent);
        ReviewAsset wide = output(ws, folder, parent, editor);
        ReviewAsset vertical = output(ws, folder, parent, editor);
        // W3 fix: the parent's own editor may not approve their own outputs (1566) — a reviewer on the project does.
        User reviewer = reviewerOn(ws, folder);
        decide(editor, wide, TaskStatusCatalog.COMPLETED).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1566));

        // One of two approved: the parent waits.
        decide(reviewer, wide, TaskStatusCatalog.COMPLETED).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentAdvance").value("OUTPUTS_PENDING"));
        // All approved, but by a reviewer who may not send (no extended permissions): still waits, says why.
        decide(reviewer, vertical, TaskStatusCatalog.COMPLETED).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentAdvance").value("NEEDS_SENDER"));
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(parent).getStatus());
        // Spec v2 §14 / R11: T1 looked and did not act — one skip row saying why, which must not read as "sent".
        TaskStatusHistory skip = lastHistory(parent);
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, skip.getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.NOT_PERMITTED, skip.getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.T1, skip.getSwitchCode());
        assertEquals(TaskStatusCatalog.REVIEW_A5, skip.getToStatus());
        assertEquals(reviewer.getId(), skip.getChangedByUserId());
        assertEquals(false, historyRepository.existsByTaskIdAndToStatus(parent.getId(), TaskStatusCatalog.REVIEW_A5));

        // An admin's approval of the last output carries it.
        decide(admin, wide, null).andExpect(status().isOk());
        decide(admin, wide, TaskStatusCatalog.COMPLETED).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentAdvance").value("SENT"))
                .andExpect(jsonPath("$.data.statusId").doesNotExist());

        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(parent).getStatus());
        assertEquals("advanceParentOnOutputsApproved", lastHistory(parent).getReason());
        assertEquals(TaskStatusHistory.Outcome.CHANGED, lastHistory(parent).getOutcome());
        assertEquals(TaskStatusHistory.SwitchCode.T1, lastHistory(parent).getSwitchCode());
        assertEquals(TaskStatusHistory.ActorType.SYSTEM, lastHistory(parent).getActorType());
        assertEquals(admin.getId(), lastHistory(parent).getChangedByUserId());
        // Output decisions reset for the client's round; the task's one client link holds every output.
        assertNull(assetRepository.findById(wide.getId()).orElseThrow().getStatusId());
        assertNull(assetRepository.findById(vertical.getId()).orElseThrow().getStatusId());
        awaitUntil("the client link holds both outputs", () -> {
            Integer items = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM \"ShareLinkItem\" i JOIN \"ShareLink\" s ON s.id = i.\"shareLinkId\" "
                            + "WHERE s.\"taskId\" = ? AND s.\"revokedAt\" IS NULL", Integer.class, parent.getId());
            return items != null && items == 2;
        });

        // VX-E11: after the move each output is pending for the client, and still says the team approved it.
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/workspaces/" + ws.getId() + "/tasks/media-summary").param("taskIds", parent.getId())
                        .header("Authorization", auth(admin)))
                .andExpect(jsonPath("$.data[0].outputs.length()").value(2))
                .andExpect(jsonPath("$.data[0].outputs[0].statusId").doesNotExist())
                .andExpect(jsonPath("$.data[0].outputs[0].reviewState").value("AWAITING_REVIEW"))
                .andExpect(jsonPath("$.data[0].outputs[0].teamApprovedAt").isNotEmpty())
                .andExpect(jsonPath("$.data[0].outputs[1].teamApprovedAt").isNotEmpty());
    }

    @Test
    void withTheRuleOffApprovingEveryOutputMovesNothing() throws Exception {
        Workspace ws = newWorkspace(false, false, false);
        User admin = member(ws, WorkspaceRole.ADMIN);
        Task parent = task(ws, admin, TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT);
        ReviewAsset only = output(ws, folder(ws, parent), parent, admin);

        decide(admin, only, TaskStatusCatalog.COMPLETED).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentAdvance").doesNotExist());
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(parent).getStatus());
    }

    // ---- 2. reopen after client feedback ----

    @Test
    void quietClientCommentsReopenTheTaskAfterTheDelay() throws Exception {
        Workspace ws = newWorkspace(false, true, false);
        User admin = member(ws, WorkspaceRole.ADMIN);
        User editor = member(ws, WorkspaceRole.MEMBER);
        Task sent = task(ws, editor, TaskStatusCatalog.REVIEW_A5, TaskKind.MEDIA);
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = 'AWAITING' WHERE id = ?", sent.getId());
        historyRepository.save(TaskStatusHistory.builder().taskId(sent.getId()).fromStatus(TaskStatusCatalog.REVIEW_A2)
                .toStatus(TaskStatusCatalog.REVIEW_A5).changedByUserId(admin.getId())
                .source(TaskStatusHistory.Source.INTERNAL).createdAt(LocalDateTime.now().minusHours(2)).build());
        ReviewAsset cut = output(ws, folder(ws, sent), sent, editor);
        // Spec v2 T2 (W3-B): only comments on the cut the task's own client link (CLIENT_BOARD) shows count — a staff link
        // never sent through Approve & send opens no window.
        ShareLink share = shareLinkRepository.save(ShareLink.builder().slug("s-" + UUID.randomUUID())
                .workspaceId(ws.getId()).taskId(sent.getId()).name("CLIENT_BOARD").createdById(admin.getId())
                .allowComments(true).allowDownload(false)
                .downloadOnlyWhenApproved(true).showAllVersions(false).build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), share.getId(), cut.getId());
        // AC51: T2 counts only comments written after it was switched on — it has been on for a while here.
        jdbcTemplate.update("UPDATE \"WorkspaceSettings\" SET \"reopenAfterClientFeedbackSince\" = ? WHERE \"workspaceId\" = ?",
                LocalDateTime.now().minusHours(3), ws.getId());

        mockMvc.perform(post("/api/v1/review/share/" + share.getSlug() + "/comments").with(csrf())
                        .header("X-Forwarded-For", "203.0.113." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "versionId", cut.getCurrentVersionId(), "body", "logo too small at 0:12",
                                "timecodeMs", 12000, "guestName", "Client", "guestEmail", "client@example.com"))))
                .andExpect(status().isCreated());

        // Still inside the quiet period: nothing moves.
        reopenJob.reopenQuietFeedback();
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(sent).getStatus());

        // 31 minutes later, no newer comment: reopened as if they had asked for changes.
        jdbcTemplate.update("UPDATE \"ReviewComment\" SET \"createdAt\" = ? WHERE \"versionId\" = ?",
                LocalDateTime.now().minusMinutes(31), cut.getCurrentVersionId());
        reopenJob.reopenQuietFeedback();
        Task reopened = reload(sent);
        assertEquals(TaskStatusCatalog.REVIEW_A6, reopened.getStatus());
        assertEquals("CHANGES", reopened.getClientReview());
        TaskStatusHistory last = lastHistory(sent);
        assertEquals(TaskStatusHistory.Source.SYSTEM, last.getSource());
        // Spec v2 §7.2 T2 step 8 (W3-B): the history says when, in Vietnam time.
        org.junit.jupiter.api.Assertions.assertTrue(
                last.getReason().startsWith("Auto: reopened after new feedback (last client comment "), last.getReason());
        assertEquals(TaskStatusHistory.Trigger.CLIENT_SILENCE, last.getTrigger());
        assertEquals(TaskStatusHistory.SwitchCode.T2, last.getSwitchCode());

        // Running again changes nothing (idempotent).
        reopenJob.reopenQuietFeedback();
        assertEquals(2, historyRepository.findByTaskIdOrderByCreatedAtAsc(sent.getId()).size());
    }

    // ---- 3. submit revised versions automatically ----

    @Test
    void aProcessedRevisionSubmitsItselfOnlyWhenTheRuleIsOn() throws Exception {
        Workspace on = newWorkspace(false, false, true);
        User editorOn = member(on, WorkspaceRole.MEMBER);
        Task revising = task(on, editorOn, TaskStatusCatalog.REVIEW_A3, TaskKind.MEDIA);
        ReviewAsset cutOn = output(on, folder(on, revising), revising, editorOn);

        taskSyncService.syncTaskOnVersionReady(on.getId(), cutOn.getId(), cutOn.getCurrentVersionId(), editorOn.getId());
        assertEquals(TaskStatusCatalog.REVIEW_A4, reload(revising).getStatus());
        TaskStatusHistory last = lastHistory(revising);
        // Spec v2 §7.2 T3 item 7 (W3-B): the history text names the version and its uploader.
        assertEquals("Auto: revised version submitted (v1 ready, uploaded by " + editorOn.getUsername() + ")",
                last.getReason());
        assertEquals(editorOn.getId(), last.getChangedByUserId());
        // §7.2 T3 item 7: "v1 ready, uploaded by <name>" — the row carries the version.
        assertEquals(TaskStatusHistory.SwitchCode.T3, last.getSwitchCode());
        assertEquals(TaskStatusHistory.Trigger.VIDEO_READY, last.getTrigger());
        assertEquals(cutOn.getCurrentVersionId(), last.getVersionId());
        assertEquals(1, last.getVersionNumber());
        // R8 / AC2: a replayed READY event changes nothing — it neither submits twice nor (spec v2) lets C1 take the
        // task on from A4 to A2: this READY already moved the task once.
        taskSyncService.syncTaskOnVersionReady(on.getId(), cutOn.getId(), cutOn.getCurrentVersionId(), editorOn.getId());
        assertEquals(TaskStatusCatalog.REVIEW_A4, reload(revising).getStatus());
        assertEquals(1, historyRepository.findByTaskIdOrderByCreatedAtAsc(revising.getId()).size());

        Workspace off = newWorkspace(false, false, false);
        User editorOff = member(off, WorkspaceRole.MEMBER);
        Task waiting = task(off, editorOff, TaskStatusCatalog.REVIEW_A3, TaskKind.MEDIA);
        ReviewAsset cutOff = output(off, folder(off, waiting), waiting, editorOff);
        taskSyncService.syncTaskOnVersionReady(off.getId(), cutOff.getId(), cutOff.getCurrentVersionId(), editorOff.getId());
        assertEquals(TaskStatusCatalog.REVIEW_A3, reload(waiting).getStatus());
        // AC53: the skip is on the record once, naming T3 — and a replayed READY (R8) does not add a second row.
        taskSyncService.syncTaskOnVersionReady(off.getId(), cutOff.getId(), cutOff.getCurrentVersionId(), editorOff.getId());
        List<TaskStatusHistory> offRows = historyRepository.findByTaskIdOrderByCreatedAtAsc(waiting.getId());
        assertEquals(1, offRows.size());
        assertEquals(TaskStatusHistory.Outcome.SKIPPED, offRows.get(0).getOutcome());
        assertEquals(TaskStatusHistory.SkipReason.SWITCH_OFF, offRows.get(0).getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.T3, offRows.get(0).getSwitchCode());
    }
}
