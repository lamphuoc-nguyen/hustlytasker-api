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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.clientchannel.entity.ClientMessageDelivery;
import xyz.hustlytasker.clientchannel.repository.ClientMessageDeliveryRepository;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.review.entity.GuestSubscription;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.GuestSubscriptionRepository;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.util.ReviewActivityTypes;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spec v2 §9.4 "Approve &amp; send", T1 (§7.2), R5/R6/R7/R11 on real Postgres (W3-A): the one send chain behind the
 * review page's button, switch T1 and an admin's move into A5 (status menu, drag, bulk); AC9, AC19, AC28, AC29, AC30, the
 * delivery-link rule, T1 losing its CAS without undoing the approval, the parent sent whole by hand, "Copy client link"
 * never minting a link, and one guest email per person per send.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ClientSendIntegrationTest {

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

    private static final String CLIENT_BOARD = "CLIENT_BOARD";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 12, 31, 18, 0);

    @MockitoBean private JavaMailSender javaMailSender;
    // §11: the guests' "ready for review" emails are counted here (one per person per send) — W5-D: the client message.
    @MockitoBean private EmailService emailService;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;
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
    @Autowired private ReviewActivityRepository activityRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private GuestSubscriptionRepository guestSubscriptionRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private ClientMessageDeliveryRepository deliveryRepository;

    private record Scene(Workspace workspace, User admin, User editor, Task task, ReviewFolder folder) {
    }

    // ================================================================================ AC9 / §9.4

    /** AC9: A4 → Approve &amp; send → A5, the client link opens with the cut, "awaiting client" set — in one commit. */
    @Test
    void ac9_approveAndSendFromA4OpensTheClientLinkAndMarksTheTask() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, false);
        ReviewAsset cut = cut(s, ReviewPipelineStatus.READY);

        approveSend(s.admin(), cut).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5))
                // The mark and the delivery link are part of the send's own commit now — the response already has them.
                .andExpect(jsonPath("$.data.clientReview").value("AWAITING"));

        Task sent = reload(s.task());
        assertEquals(TaskStatusCatalog.REVIEW_A5, sent.getStatus());
        assertEquals("AWAITING", sent.getClientReview());
        assertNull(sent.getClientReviewedAt());
        assertEquals(DEADLINE, sent.getDeadline(), "R3': the deadline is kept");
        ShareLink link = liveLink(s.task());
        assertTrue(sent.getProductLink().endsWith("/r/" + link.getSlug()), "an empty delivery link is filled");
        mockMvc.perform(get("/api/v1/review/share/" + link.getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assets.length()").value(1))
                .andExpect(jsonPath("$.data.assets[0].id").value(cut.getId()));
        TaskStatusHistory row = last(s.task());
        assertEquals(TaskStatusHistory.Outcome.CHANGED, row.getOutcome());
        assertEquals(TaskStatusHistory.Trigger.GUIDED_BUTTON, row.getTrigger());
        assertEquals(s.admin().getId(), row.getChangedByUserId());
        assertEquals(TaskStatusCatalog.REVIEW_A4, row.getFromStatus());
        assertEquals(1, sentActivities(s.task()).size());
        awaitUntil("§11: the editor hears the work went to the client",
                () -> titled(s.editor(), "Task sent to the client").size() == 1);
    }

    /** §9.4: the delivery link is refreshed when it is an OLD review link of this task (the link a previous send left). */
    @Test
    void anOldReviewLinkInTheDeliveryLinkIsReplacedByTheNewOne() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A7, TaskKind.MEDIA, false);
        ReviewAsset cut = cut(s, ReviewPipelineStatus.READY);
        ShareLink old = shareLinkRepository.save(ShareLink.builder().slug(UUID.randomUUID().toString())
                .workspaceId(s.workspace().getId()).taskId(s.task().getId()).name(CLIENT_BOARD)
                .createdById(s.admin().getId()).revokedAt(LocalDateTime.now().minusDays(1)).build());
        jdbcTemplate.update("UPDATE \"Task\" SET \"productLink\" = ? WHERE id = ?",
                "https://portal.example/r/" + old.getSlug(), s.task().getId());

        approveSend(s.admin(), cut).andExpect(status().isOk());

        ShareLink fresh = liveLink(s.task());
        assertTrue(!fresh.getId().equals(old.getId()));
        assertTrue(reload(s.task()).getProductLink().endsWith("/r/" + fresh.getSlug()), reload(s.task()).getProductLink());
    }

    // ================================================================================ AC19

    /** AC19: two managers press send at the same moment — one wins, the other gets a clear error; one link, one row. */
    @Test
    void ac19_twoManagersSendingAtOnce_oneWinsTheOtherGetsAClearError() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, false);
        User secondAdmin = newUser("admin2");
        member(s.workspace(), secondAdmin, WorkspaceRole.ADMIN);
        ReviewAsset cut = cut(s, ReviewPipelineStatus.READY);

        CyclicBarrier together = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<MvcResult>> calls = new ArrayList<>();
            for (User sender : List.of(s.admin(), secondAdmin)) {
                calls.add(pool.submit(() -> {
                    together.await(5, TimeUnit.SECONDS);
                    return approveSend(sender, cut).andReturn();
                }));
            }
            List<Integer> statuses = new ArrayList<>();
            List<Integer> codes = new ArrayList<>();
            for (Future<MvcResult> call : calls) {
                MvcResult result = call.get(30, TimeUnit.SECONDS);
                statuses.add(result.getResponse().getStatus());
                JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
                codes.add(body.path("code").asInt());
            }
            assertEquals(1, statuses.stream().filter(code -> code == 200).count(), statuses.toString());
            int loser = codes.get(statuses.indexOf(409));
            assertTrue(loser == 1560 || loser == 1128, "a clear error, not a 500: " + codes);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(s.task()).getStatus());
        assertEquals(1, historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId()).stream()
                .filter(r -> TaskStatusCatalog.REVIEW_A5.equals(r.getToStatus())
                        && r.getOutcome() == TaskStatusHistory.Outcome.CHANGED).count());
        assertEquals(1, shareLinkRepository.findAll().stream().filter(l -> s.task().getId().equals(l.getTaskId())).count(),
                "one task, one client link");
        assertEquals(1, sentActivities(s.task()).size());

        // Pressed again afterwards: already with the client — said plainly.
        approveSend(secondAdmin, cut).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1560));
    }

    // ================================================================================ T1: AC28, AC29, AC30, R7

    /**
     * AC28: T1 on, a parent with 3 outputs, 2 approved, an admin approves the 3rd — the parent is at A5, all 3 on ONE
     * client link, every output's decision reset; a guest following two of them gets ONE email for the send (§11).
     */
    @Test
    void ac28_t1SendsTheWholeParentOnOneLinkAndResetsTheDecisions() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, true);
        ReviewAsset wide = cut(s, ReviewPipelineStatus.READY);
        ReviewAsset square = cut(s, ReviewPipelineStatus.READY);
        ReviewAsset vertical = cut(s, ReviewPipelineStatus.READY);
        approveInDb(wide);
        approveInDb(square);
        String follower = "client-" + UUID.randomUUID() + "@example.com";
        String other = "other-" + UUID.randomUUID() + "@example.com";
        follow(s, follower, wide);
        follow(s, follower, vertical);
        follow(s, other, square);

        decide(s.admin(), vertical, TaskStatusCatalog.COMPLETED).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentAdvance").value("SENT"))
                .andExpect(jsonPath("$.data.statusId").doesNotExist());

        Task parent = reload(s.task());
        assertEquals(TaskStatusCatalog.REVIEW_A5, parent.getStatus());
        assertEquals("AWAITING", parent.getClientReview());
        ShareLink link = liveLink(s.task());
        assertEquals(3, itemsOn(link));
        for (ReviewAsset output : List.of(wide, square, vertical)) {
            assertNull(assetRepository.findById(output.getId()).orElseThrow().getStatusId(), "the client decides each one");
        }
        TaskStatusHistory row = last(s.task());
        assertEquals(TaskStatusHistory.SwitchCode.T1, row.getSwitchCode());
        assertEquals(TaskStatusHistory.ActorType.SYSTEM, row.getActorType());
        assertEquals(s.admin().getId(), row.getChangedByUserId());
        // W5-D: the guests' email is the client message READY_FOR_REVIEW now — still ONE per person per send (the follower
        // of two outputs included), English, naming the task.
        String subject = "\"" + parent.getTitle() + "\" is ready for your review";
        verify(emailService, timeout(5_000).times(1)).sendClientMessageEmail(eq(follower), eq(subject), anyList(),
                any(), argThat(url -> url != null && url.endsWith("/r/" + link.getSlug())), any(),
                argThat(unsub -> unsub != null && unsub.contains("/r/unsubscribe?token=")), any());
        verify(emailService, timeout(5_000).times(1)).sendClientMessageEmail(eq(other), eq(subject), anyList(), any(),
                any(), any(), anyString(), any());
        awaitUntil("one READY_FOR_REVIEW delivery per person for the send", () -> readyDeliveries(s.task()).size() == 2);
        Thread.sleep(300);
        assertEquals(2, readyDeliveries(s.task()).size(), () -> readyDeliveries(s.task()).toString());
    }

    private List<ClientMessageDelivery> readyDeliveries(Task task) {
        return deliveryRepository.findByWorkspaceIdAndTaskIdOrderByCreatedAtAscIdAsc(task.getWorkspaceId(), task.getId())
                .stream().filter(d -> d.getKind() == ClientMessageKind.READY_FOR_REVIEW).toList();
    }

    /**
     * AC29 / R11: T1 on, the last approver may not send — nothing moves, the approver is told someone with the right must
     * send, the manager that the parent is ready (once, R8), one NOT_PERMITTED row; the admin then sends with the button
     * and the whole parent goes (item 3). W3 fix: the approver is a REVIEWER (another member who works on the project),
     * not the task's own editor — whose self-approval is refused (1566, below).
     */
    @Test
    void ac29_t1WithoutTheRightToSendMovesNothingAndTellsTheApproverAndTheManager() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, true);
        ReviewAsset wide = cut(s, ReviewPipelineStatus.READY);
        ReviewAsset vertical = cut(s, ReviewPipelineStatus.READY);
        approveInDb(wide);
        User reviewer = reviewerOn(s);

        decide(reviewer, vertical, TaskStatusCatalog.COMPLETED).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentAdvance").value("NEEDS_SENDER"));
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());
        TaskStatusHistory skip = last(s.task());
        assertEquals(TaskStatusHistory.SkipReason.NOT_PERMITTED, skip.getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.T1, skip.getSwitchCode());
        awaitUntil("the approver is told", () -> titled(reviewer, "All videos are approved — someone who may send to the client needs to send it").size() == 1);
        awaitUntil("the manager is told", () -> titled(s.admin(), "Task ready to send to the client").size() == 1);

        // R8: the same approval of the same cuts again repeats nothing.
        decide(reviewer, vertical, null).andExpect(status().isOk());
        decide(reviewer, vertical, TaskStatusCatalog.COMPLETED).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentAdvance").value("NEEDS_SENDER"));
        assertEquals(1, historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId()).stream()
                .filter(r -> r.getSkipReason() == TaskStatusHistory.SkipReason.NOT_PERMITTED).count());
        Thread.sleep(300);
        assertEquals(1, titled(s.admin(), "Task ready to send to the client").size());

        // The admin still has the button — and it sends the whole parent.
        approveSend(s.admin(), wide).andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(s.task()).getStatus());
        assertEquals(2, itemsOn(liveLink(s.task())));
    }

    /** AC30 / Q1-B: T1 off — approving 1 of 3 moves nothing; sending it sends just that output and the task follows it. */
    @Test
    void ac30_withT1OffTheTaskFollowsTheOutputThatIsSent() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, false);
        ReviewAsset first = cut(s, ReviewPipelineStatus.READY);
        ReviewAsset second = cut(s, ReviewPipelineStatus.READY);
        ReviewAsset third = cut(s, ReviewPipelineStatus.READY);

        decide(s.admin(), first, TaskStatusCatalog.COMPLETED).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentAdvance").doesNotExist());
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());

        approveSend(s.admin(), first).andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(s.task()).getStatus());
        ShareLink link = liveLink(s.task());
        assertEquals(1, itemsOn(link));
        // R5: the other outputs never reach the client through "Copy client link" — they were not sent.
        copyLink(s.admin(), second).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1561));
        copyLink(s.admin(), third).andExpect(status().isConflict());
        copyLink(s.admin(), first).andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(link.getId()));
        assertEquals(1, itemsOn(link));
    }

    /** Item 3: Approve &amp; send by hand on a parent whose other outputs are approved sends every output — T1 off. */
    @Test
    void approveAndSendOnAParentSendsEveryOutputWhenTheOthersAreApproved_evenWithT1Off() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A4, TaskKind.PARENT, false);
        ReviewAsset wide = cut(s, ReviewPipelineStatus.READY);
        ReviewAsset vertical = cut(s, ReviewPipelineStatus.READY);
        approveInDb(wide);

        approveSend(s.admin(), vertical).andExpect(status().isOk());

        assertEquals(2, itemsOn(liveLink(s.task())));
        assertNull(assetRepository.findById(wide.getId()).orElseThrow().getStatusId());
        assertEquals("sentWithEveryOutput", last(s.task()).getReason());
        assertEquals(2, sentActivities(s.task()).size());
    }

    /**
     * R7 / principle 6: T1 loses its CAS to a concurrent change of the parent — the approval STILL commits, T1 answers
     * SKIPPED, nothing is sent, and the history has the LOST_OPTIMISTIC_LOCK row (before W3-A the approval failed with 1128).
     */
    @Test
    void t1LosingItsCasNeverUndoesTheApproval() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, true);
        ReviewAsset only = cut(s, ReviewPipelineStatus.READY);

        // Somebody edits the task (a version bump) and holds the row until T1's CAS has to wait for it, then commits.
        CountDownLatch locked = new CountDownLatch(1);
        Thread editor = new Thread(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            jdbcTemplate.update("UPDATE \"Task\" SET version = version + 1 WHERE id = ?", s.task().getId());
            locked.countDown();
            try {
                Thread.sleep(1_500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        editor.start();
        assertTrue(locked.await(5, TimeUnit.SECONDS));

        decide(s.admin(), only, TaskStatusCatalog.COMPLETED).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentAdvance").value("SKIPPED"))
                .andExpect(jsonPath("$.data.statusId").value(TaskStatusCatalog.COMPLETED));
        editor.join(5_000);

        assertEquals(TaskStatusCatalog.COMPLETED, assetRepository.findById(only.getId()).orElseThrow().getStatusId(),
                "the approval committed");
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());
        TaskStatusHistory skip = last(s.task());
        assertEquals(TaskStatusHistory.SkipReason.LOST_OPTIMISTIC_LOCK, skip.getSkipReason());
        assertEquals(TaskStatusHistory.SwitchCode.T1, skip.getSwitchCode());
        assertTrue(shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(s.task().getId(), CLIENT_BOARD).isEmpty(),
                "nothing reached the client");
    }

    // ================================================================================ W3 fix

    /**
     * R5 / R6 (W3 fix): the task's own editor marking their own output "Hoàn tất" is not an internal review — a whole
     * parent sent by hand, or T1, would carry it to the client unreviewed. Refused (1566), setting and clearing alike,
     * unless the workspace lets them send themselves (Extended editor permissions). Other statuses stay theirs.
     */
    @Test
    void theTasksEditorCannotApproveTheirOwnOutput_unlessTheyMaySendIt() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, false);
        ReviewAsset cut = cut(s, ReviewPipelineStatus.READY);

        decide(s.editor(), cut, TaskStatusCatalog.COMPLETED).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1566));
        assertNull(assetRepository.findById(cut.getId()).orElseThrow().getStatusId());
        decide(s.editor(), cut, TaskStatusCatalog.REVIEW_A3).andExpect(status().isOk());
        approveInDb(cut);
        decide(s.editor(), cut, null).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1566));
        assertEquals(TaskStatusCatalog.COMPLETED, assetRepository.findById(cut.getId()).orElseThrow().getStatusId(),
                "the editor cannot undo the team's approval either");

        assetRepository.setStatus(cut.getId(), null);
        WorkspaceSettings settings = settingsRepository.findById(s.workspace().getId()).orElseThrow();
        settings.setExtendedEditorPermissions(true);
        settingsRepository.save(settings);
        decide(s.editor(), cut, TaskStatusCatalog.COMPLETED).andExpect(status().isOk());
    }

    /**
     * §9.4 / R5 (W3 fix): Approve &amp; send carries the version the reviewer had on screen — a newer head is a cut nobody
     * reviewed: refused (1565), nothing sent. Without it (older clients) the head goes, as before.
     */
    @Test
    void approveAndSendRefusesWhenTheHeadIsNotTheVersionOnScreen() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, false);
        ReviewAsset cut = cut(s, ReviewPipelineStatus.READY);

        approveSend(s.admin(), cut, "a-version-nobody-has").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1565));
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());
        assertTrue(shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(s.task().getId(), CLIENT_BOARD).isEmpty());

        approveSend(s.admin(), cut, cut.getCurrentVersionId()).andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(s.task()).getStatus());
    }

    /**
     * §9.4 / R5 (W3 fix): a READY of the cut commits while the send runs. The send takes the cut's row lock (the one the
     * READY holds while it moves the head and runs V7's revoke) and reads the head under it — so it sees v2, not the v1
     * the reviewer approved, and refuses. Before, it read v1, passed, and committed A5 with a live link serving v2.
     */
    @Test
    void aReadyLandingMidSendIsSeenUnderTheCutsLock() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, false);
        ReviewAsset cut = cut(s, ReviewPipelineStatus.READY);
        String v1 = cut.getCurrentVersionId();
        ReviewVersion v2 = versionRepository.save(ReviewVersion.builder().assetId(cut.getId()).versionNumber(2)
                .workspaceId(s.workspace().getId()).fileName("v2.mp4").mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4").sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW).uploaderId(s.editor().getId()).build());

        CountDownLatch locked = new CountDownLatch(1);
        Thread ready = new Thread(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            jdbcTemplate.queryForList("SELECT id FROM \"ReviewAsset\" WHERE id = ? FOR UPDATE", cut.getId());
            jdbcTemplate.update("UPDATE \"ReviewAsset\" SET \"currentVersionId\" = ? WHERE id = ?", v2.getId(), cut.getId());
            locked.countDown();
            try {
                Thread.sleep(1_500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        ready.start();
        assertTrue(locked.await(5, TimeUnit.SECONDS));

        approveSend(s.admin(), cut, v1).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1565));
        ready.join(5_000);

        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());
        assertTrue(shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(s.task().getId(), CLIENT_BOARD).isEmpty(),
                "no link serves the head nobody reviewed");
    }

    /**
     * §9.4 (W3 fix): the task is with the client but its link died (expired). Copy client link says so (1564) instead of
     * "send it first", and Approve &amp; send at A5 re-sends — a new link replaces the dead one — instead of "already sent"
     * (1560), which looped the manager between the two. With a live link, "already sent" stands (AC19).
     */
    @Test
    void aDeadClientLinkAtA5IsSaidPlainlyAndReSent() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, false);
        ReviewAsset cut = cut(s, ReviewPipelineStatus.READY);
        approveSend(s.admin(), cut).andExpect(status().isOk());
        ShareLink first = liveLink(s.task());
        jdbcTemplate.update("UPDATE \"ShareLink\" SET \"expiresAt\" = ? WHERE id = ?",
                LocalDateTime.now().minusDays(1), first.getId());

        copyLink(s.admin(), cut).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1564));

        approveSend(s.admin(), cut).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5))
                .andExpect(jsonPath("$.data.clientReview").value("AWAITING"));
        ShareLink second = liveLink(s.task());
        assertTrue(!second.getId().equals(first.getId()), "a new link replaced the dead one");
        assertTrue(reload(s.task()).getProductLink().endsWith("/r/" + second.getSlug()));
        copyLink(s.admin(), cut).andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(second.getId()));
        assertEquals(2, historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId()).stream()
                .filter(r -> TaskStatusCatalog.REVIEW_A5.equals(r.getToStatus())
                        && r.getOutcome() == TaskStatusHistory.Outcome.CHANGED).count());

        approveSend(s.admin(), cut).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1560));
    }

    /**
     * §9.4 (W3 fix, V69): the editor's own "submit by link" is replaced by the review link at the send — the client's
     * "View delivery" opens the cut that was sent; a link a manager typed stays through the next send.
     */
    @Test
    void theEditorsSubmittedLinkIsReplacedAtTheSend_aManagersTypedLinkStays() throws Exception {
        Scene s = scene(TaskStatusCatalog.IN_PROGRESS, TaskKind.MEDIA, false);
        ReviewAsset cut = cut(s, ReviewPipelineStatus.READY);
        mockMvc.perform(post("/api/v1/tasks/" + s.task().getId() + "/submit").with(csrf())
                        .header("Authorization", bearer(s.editor())).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", reload(s.task()).getVersion(),
                                "productLink", "https://drive.example/editor-render"))))
                .andExpect(status().isOk());
        assertEquals("https://drive.example/editor-render", reload(s.task()).getProductLink());

        approveSend(s.admin(), cut).andExpect(status().isOk());
        assertTrue(reload(s.task()).getProductLink().endsWith("/r/" + liveLink(s.task()).getSlug()),
                reload(s.task()).getProductLink());

        Map<String, Object> back = new HashMap<>();
        back.put("status", TaskStatusCatalog.REVIEW_A4);
        back.put("version", reload(s.task()).getVersion());
        back.put("productLink", "https://frame.example/final-cut");
        mockMvc.perform(patch("/api/v1/tasks/" + s.task().getId() + "/status").with(csrf())
                        .header("Authorization", bearer(s.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(back)))
                .andExpect(status().isOk());
        approveSend(s.admin(), cut).andExpect(status().isOk());
        assertEquals("https://frame.example/final-cut", reload(s.task()).getProductLink(), "never over a manager's link");
    }

    /**
     * W3 fix (defence in depth): two live client links of one task (an old one revived by hand before that was refused)
     * no longer turn every send into a 500 — the newest is reused, the other revoked.
     */
    @Test
    void twoLiveClientLinksNeverBreakTheSend() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, false);
        ReviewAsset cut = cut(s, ReviewPipelineStatus.READY);
        ShareLink older = shareLinkRepository.save(ShareLink.builder().slug(UUID.randomUUID().toString())
                .workspaceId(s.workspace().getId()).taskId(s.task().getId()).name(CLIENT_BOARD)
                .createdById(s.admin().getId()).build());
        ShareLink newer = shareLinkRepository.save(ShareLink.builder().slug(UUID.randomUUID().toString())
                .workspaceId(s.workspace().getId()).taskId(s.task().getId()).name(CLIENT_BOARD)
                .createdById(s.admin().getId()).build());
        jdbcTemplate.update("UPDATE \"ShareLink\" SET \"createdAt\" = ? WHERE id = ?",
                LocalDateTime.now().minusDays(3), older.getId());

        approveSend(s.admin(), cut).andExpect(status().isOk());

        ShareLink live = liveLink(s.task());
        assertEquals(newer.getId(), live.getId());
        assertTrue(shareLinkRepository.findById(older.getId()).orElseThrow().getRevokedAt() != null);
    }

    // ================================================================================ item 4: the admin's move into A5

    /** Item 4: an admin's drag into A5 is the same send — link, mark, delivery link, history (DRAG, the admin). */
    @Test
    void anAdminsDragIntoA5SendsTheTaskThroughTheSameChain() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, false);
        ReviewAsset cut = cut(s, ReviewPipelineStatus.READY);
        cut(s, ReviewPipelineStatus.PROCESSING);

        move(s.admin(), s.task(), TaskStatusCatalog.REVIEW_A5, "DRAG").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));

        Task sent = reload(s.task());
        assertEquals("AWAITING", sent.getClientReview());
        ShareLink link = liveLink(s.task());
        assertEquals(1, itemsOn(link), "only the finished cut goes");
        assertTrue(sent.getProductLink().endsWith("/r/" + link.getSlug()));
        TaskStatusHistory row = last(s.task());
        assertEquals(TaskStatusHistory.Trigger.DRAG, row.getTrigger());
        assertEquals(s.admin().getId(), row.getChangedByUserId());
        assertEquals(TaskStatusHistory.Outcome.CHANGED, row.getOutcome());
        assertEquals(1, historyRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId()).size(), "one row, not two");
        mockMvc.perform(get("/api/v1/review/share/" + link.getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(jsonPath("$.data.assets[0].id").value(cut.getId()));
    }

    /** Item 4: nothing finished processing — refused plainly (1562), nothing written; editors never, even with extended permissions. */
    @Test
    void anA5MoveWithNothingToSendIsRefused_andEditorsNeverSendThroughTheStatusMenu() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, false);
        cut(s, ReviewPipelineStatus.PROCESSING);
        move(s.admin(), s.task(), TaskStatusCatalog.REVIEW_A5, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1562));
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());
        assertTrue(shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(s.task().getId(), CLIENT_BOARD).isEmpty());

        cut(s, ReviewPipelineStatus.READY);
        WorkspaceSettings settings = settingsRepository.findById(s.workspace().getId()).orElseThrow();
        settings.setExtendedEditorPermissions(true);
        settingsRepository.save(settings);
        move(s.editor(), s.task(), TaskStatusCatalog.REVIEW_A5, "DRAG").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1130));
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());
    }

    /** Item 4: the bulk bar — each row is its own send; a task with nothing to send fails alone. */
    @Test
    void aBulkMoveIntoA5SendsEachTaskThatHasSomethingToSend() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.MEDIA, false);
        cut(s, ReviewPipelineStatus.READY);
        Task empty = taskRepository.save(Task.builder().title("Empty_" + UUID.randomUUID())
                .workspaceId(s.workspace().getId()).profileId(s.workspace().getProfileId())
                .status(TaskStatusCatalog.REVIEW_A2).kind(TaskKind.MEDIA).assigneeId(s.editor().getId())
                .assignedById(s.admin().getId()).value(BigDecimal.ZERO).isArchived(false).isPenalized(false).version(0)
                .build());

        mockMvc.perform(post("/api/v1/workspaces/" + s.workspace().getId() + "/tasks/bulk/status").with(csrf())
                        .header("Authorization", bearer(s.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("status", TaskStatusCatalog.REVIEW_A5,
                                "items", List.of(Map.of("taskId", s.task().getId(), "version", 0),
                                        Map.of("taskId", empty.getId(), "version", 0))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(1));

        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(s.task()).getStatus());
        assertEquals("AWAITING", reload(s.task()).getClientReview());
        assertEquals(TaskStatusHistory.Trigger.BULK, last(s.task()).getTrigger());
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(empty).getStatus());
    }

    // ================================================================================ fixtures

    private Scene scene(String status, TaskKind kind, boolean t1) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("WS_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        WorkspaceSettings settings = WorkspaceSettings.defaults(ws.getId());
        settings.setAdvanceParentOnOutputsApproved(t1);
        settingsRepository.save(settings);
        User admin = newUser("admin");
        User editor = newUser("editor");
        member(ws, admin, WorkspaceRole.ADMIN);
        member(ws, editor, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder().title("Task_" + UUID.randomUUID()).workspaceId(ws.getId())
                .profileId(profile.getId()).status(status).kind(kind).assigneeId(editor.getId())
                .assignedById(admin.getId()).deadline(DEADLINE).value(BigDecimal.ZERO).isArchived(false)
                .isPenalized(false).version(0).build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder().workspaceId(ws.getId()).name("root").path("/")
                .depth(0).systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        return new Scene(ws, admin, editor, task, folder);
    }

    /** An output of the scene's task whose head version is in {@code head} state. */
    private ReviewAsset cut(Scene s, ReviewPipelineStatus head) {
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder().folderId(s.folder().getId())
                .workspaceId(s.workspace().getId()).taskId(s.task().getId()).name("out_" + UUID.randomUUID())
                .mediaKind(ReviewMediaKind.VIDEO).createdById(s.editor().getId()).build());
        ReviewVersion version = versionRepository.save(ReviewVersion.builder().assetId(asset.getId()).versionNumber(1)
                .workspaceId(s.workspace().getId()).fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4").sizeBytes(1024L).pipelineStatus(head).reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(s.editor().getId()).build());
        asset.setCurrentVersionId(version.getId());
        return assetRepository.save(asset);
    }

    private void approveInDb(ReviewAsset asset) {
        assetRepository.setStatus(asset.getId(), TaskStatusCatalog.COMPLETED);
    }

    /** A guest who verified their email for notices about {@code asset} (§11 recipients of the "ready" email). */
    private void follow(Scene s, String email, ReviewAsset asset) {
        ShareLink staffLink = shareLinkRepository.save(ShareLink.builder().slug(UUID.randomUUID().toString())
                .workspaceId(s.workspace().getId()).createdById(s.admin().getId()).build());
        guestSubscriptionRepository.save(GuestSubscription.builder().email(email).assetId(asset.getId())
                .shareLinkId(staffLink.getId()).verifiedAt(LocalDateTime.now())
                .unsubscribeToken(UUID.randomUUID().toString()).build());
    }

    private ResultActions approveSend(User user, ReviewAsset asset) throws Exception {
        return mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/approve-send").with(csrf())
                .header("Authorization", bearer(user)));
    }

    /** Approve &amp; send with the version the reviewer had on screen (§9.4, W3 fix). */
    private ResultActions approveSend(User user, ReviewAsset asset, String expectedVersionId) throws Exception {
        return mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/approve-send").with(csrf())
                .param("expectedVersionId", expectedVersionId)
                .header("Authorization", bearer(user)));
    }

    /**
     * A reviewer who may not send: a MEMBER who is not the task's editor but works on the same project — the scene's
     * folder sits under a project folder tagged with a task of theirs, so they see (and may decide on) its files.
     */
    private User reviewerOn(Scene s) {
        User reviewer = newUser("reviewer");
        member(s.workspace(), reviewer, WorkspaceRole.MEMBER);
        Task theirs = taskRepository.save(Task.builder().title("Theirs_" + UUID.randomUUID())
                .workspaceId(s.workspace().getId()).profileId(s.workspace().getProfileId())
                .status(TaskStatusCatalog.IN_PROGRESS).kind(TaskKind.MEDIA).assigneeId(reviewer.getId())
                .assignedById(s.admin().getId()).value(BigDecimal.ZERO).isArchived(false).isPenalized(false).version(0)
                .build());
        ReviewFolder project = folderRepository.save(ReviewFolder.builder().workspaceId(s.workspace().getId())
                .name("project").path("/").depth(0).systemKey("project:" + UUID.randomUUID()).taskId(theirs.getId()).build());
        jdbcTemplate.update("UPDATE \"ReviewFolder\" SET \"parentId\" = ? WHERE id = ?", project.getId(), s.folder().getId());
        return reviewer;
    }

    private ResultActions copyLink(User user, ReviewAsset asset) throws Exception {
        return mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/share").with(csrf())
                .header("Authorization", bearer(user)));
    }

    private ResultActions decide(User user, ReviewAsset asset, String statusId) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("statusId", statusId);
        return mockMvc.perform(put("/api/v1/review/assets/" + asset.getId() + "/status").with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions move(User user, Task task, String status, String via) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("status", status);
        body.put("version", reload(task).getVersion());
        if (via != null) {
            body.put("via", via);
        }
        return mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/status").with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ShareLink liveLink(Task task) {
        return shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(task.getId(), CLIENT_BOARD)
                .orElseThrow(() -> new AssertionError("no live client link"));
    }

    private int itemsOn(ShareLink link) {
        Integer items = jdbcTemplate.queryForObject("SELECT count(*) FROM \"ShareLinkItem\" WHERE \"shareLinkId\" = ?",
                Integer.class, link.getId());
        return items == null ? 0 : items;
    }

    private List<ReviewActivity> sentActivities(Task task) {
        return activityRepository.findAll().stream()
                .filter(a -> task.getId().equals(a.getTaskId())
                        && ReviewActivityTypes.TASK_SENT_TO_CLIENT.equals(a.getType()))
                .toList();
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private TaskStatusHistory last(Task task) {
        List<TaskStatusHistory> rows = historyRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        return rows.get(rows.size() - 1);
    }

    private List<Notification> titled(User user, String title) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()) && title.equals(n.getTitle()))
                .toList();
    }

    private void awaitUntil(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Not within 10s: " + what);
            }
            Thread.sleep(50);
        }
    }

    private static String guestIp() {
        return "198.51.100." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1);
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
