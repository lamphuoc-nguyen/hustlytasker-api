package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.util.ReviewActivityTypes;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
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
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * RV Giai đoạn C — hành động F07 còn thiếu (C1 feedback-done · C2 confirm-complete · C3 status asset · C4 resolve ·
 * C5 Copy link khách · C7 lịch sử) và hai lỗi thật đã sửa của hai hành động cũ (RV-5 · RV-20).
 *
 * <p>Mọi hành vi còn lại theo Java trước RV (chủ dự án chốt 2026-09-10: Java là chuẩn, hệ cũ chỉ tham khảo luồng).
 * Vài test ghim đúng điều đó: deadline chỉ xoá ở Revision/Hoàn tất (F04 D2), link khách là {@code CLIENT_BOARD} theo
 * task, approve-send trỏ productLink vào link đó, confirm-fix báo admin qua {@code TaskAdminNotifier}.
 *
 * <p>Không mock service nào: đi đúng endpoint thật, kiểm hệ quả trên DB — cùng nguyên tắc
 * {@code TeamReviewStatusIntegrationTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewTaskActionsIntegrationTest {

    private static final String COMPLETED_TITLE = "Task đã hoàn tất";
    private static final String FIX_CONFIRMED_TITLE = "Editor đã xác nhận sửa xong feedback";
    private static final String CLIENT_BOARD = "CLIENT_BOARD";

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

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository taskStatusHistoryRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewCommentRepository commentRepository;
    @Autowired private ReviewActivityRepository activityRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private NotificationRepository notificationRepository;

    // ================================================================================ Velox agency settings (V33)

    @Test
    void workspaceSettingsReadAsDefaultsAndOnlyAnAdminChangesThem() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        String url = "/api/v1/workspaces/" + s.workspace().getId() + "/settings";

        mockMvc.perform(get(url).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.extendedEditorPermissions").value(false))
                .andExpect(jsonPath("$.data.supervisorReviewEveryRound").value(true));
        mockMvc.perform(patch(url).with(csrf()).header("Authorization", bearerFor(s.editor()))
                        .contentType("application/json").content("{\"extendedEditorPermissions\":true}"))
                .andExpect(status().is4xxClientError());
        // Null = keep: turning one policy on leaves the other as it was.
        mockMvc.perform(patch(url).with(csrf()).header("Authorization", bearerFor(s.admin()))
                        .contentType("application/json").content("{\"extendedEditorPermissions\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.extendedEditorPermissions").value(true))
                .andExpect(jsonPath("$.data.supervisorReviewEveryRound").value(true));

        // Another workspace's admin can't read or change it.
        Scene other = scene(TaskStatusCatalog.REVIEW_A2);
        mockMvc.perform(get(url).header("Authorization", bearerFor(other.admin())))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void theAssignedEditorSendsOnlyWithExtendedPermissionsAndLaterRoundsNeedASupervisorByDefault() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        String send = "/api/v1/review/assets/" + s.asset().getId() + "/approve-send";
        String settings = "/api/v1/workspaces/" + s.workspace().getId() + "/settings";
        String reviewAsset = "/api/v1/tasks/" + s.task().getId() + "/review-asset";

        // Default: admin-only, as before V33.
        mockMvc.perform(get(reviewAsset).header("Authorization", bearerFor(s.editor())))
                .andExpect(jsonPath("$.data.callerCanSendToClient").value(false));
        mockMvc.perform(post(send).with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().is4xxClientError());
        assertEquals(TaskStatusCatalog.REVIEW_A2, taskRepository.findById(s.task().getId()).orElseThrow().getStatus());

        // Extended permissions: the assignee sends the first round themselves; another member still can't.
        mockMvc.perform(patch(settings).with(csrf()).header("Authorization", bearerFor(s.admin()))
                        .contentType("application/json").content("{\"extendedEditorPermissions\":true}"))
                .andExpect(status().isOk());
        User bystander = newUser("bystander");
        addMember(s.workspace(), bystander, WorkspaceRole.MEMBER);
        mockMvc.perform(post(send).with(csrf()).header("Authorization", bearerFor(bystander)))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(get(reviewAsset).header("Authorization", bearerFor(s.editor())))
                .andExpect(jsonPath("$.data.callerCanSendToClient").value(true));
        mockMvc.perform(post(send).with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A5, taskRepository.findById(s.task().getId()).orElseThrow().getStatus());

        // The client asked for changes and the fix is in (A7): with supervisor review every round, an admin sends it.
        Task revised = taskRepository.findById(s.task().getId()).orElseThrow();
        revised.setStatus(TaskStatusCatalog.REVIEW_A7);
        taskRepository.saveAndFlush(revised);
        mockMvc.perform(get(reviewAsset).header("Authorization", bearerFor(s.editor())))
                .andExpect(jsonPath("$.data.callerCanSendToClient").value(false));
        mockMvc.perform(post(send).with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().is4xxClientError());

        // Supervisor review off: the editor re-sends the revision.
        mockMvc.perform(patch(settings).with(csrf()).header("Authorization", bearerFor(s.admin()))
                        .contentType("application/json").content("{\"supervisorReviewEveryRound\":false}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(send).with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A5, taskRepository.findById(s.task().getId()).orElseThrow().getStatus());
    }

    /**
     * VX-R01 — the client link is the client's access, so it follows the same permissions as Approve & send: an editor
     * stopped at internal review can't mint it (or a staff link holding the same cut), and can once the work has been
     * sent. Otherwise "Editors stop at internal review" would only stop the button, not the editor.
     */
    @Test
    void theClientLinkFollowsTheSameSendPermissionsAsApproveAndSend() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        String clientLink = "/api/v1/review/assets/" + s.asset().getId() + "/share";
        String staffLinks = "/api/v1/review/shares";
        String staffBody = "{\"workspaceId\":\"" + s.workspace().getId() + "\",\"assetIds\":[\"" + s.asset().getId() + "\"]}";
        String settings = "/api/v1/workspaces/" + s.workspace().getId() + "/settings";

        // Default (admin-only sending): the assigned editor gets neither link; the admin gets both. Editor scope: staff
        // share links are admin-only for editors outright (WORKSPACE_ACCESS_DENIED), before any send-permission check.
        mockMvc.perform(post(clientLink).with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1402));
        mockMvc.perform(post(staffLinks).with(csrf()).header("Authorization", bearerFor(s.editor()))
                        .contentType("application/json").content(staffBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));
        mockMvc.perform(post(clientLink).with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").isNotEmpty());

        // Extended editor permissions: the editor may send this round, so the link is theirs too.
        mockMvc.perform(patch(settings).with(csrf()).header("Authorization", bearerFor(s.admin()))
                        .contentType("application/json").content("{\"extendedEditorPermissions\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(clientLink).with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk());
        // ...but never a staff share link: that stays an admin's, whatever the send policy.
        mockMvc.perform(post(staffLinks).with(csrf()).header("Authorization", bearerFor(s.editor()))
                        .contentType("application/json").content(staffBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1103));

        // Off again, but the work has been with the client: the link is already out there, so it stays readable.
        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/approve-send")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk());
        mockMvc.perform(patch(settings).with(csrf()).header("Authorization", bearerFor(s.admin()))
                        .contentType("application/json").content("{\"extendedEditorPermissions\":false}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(clientLink).with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk());
    }

    // ================================================================================ C1 feedback-done

    @Test
    void adminClosesTheFeedbackSessionFromA2AndTheDeadlineStays() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        LocalDateTime deadline = withDeadline(s.task());

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/feedback-done")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A3));

        Task task = reload(s.task());
        assertEquals(TaskStatusCatalog.REVIEW_A3, task.getStatus());
        assertEquals(deadline, task.getDeadline(), "F04 D2: chỉ Revision/Hoàn tất xoá deadline");
        TaskStatusHistory last = lastHistory(task);
        assertEquals(TaskStatusCatalog.REVIEW_A2, last.getFromStatus());
        assertEquals(s.admin().getId(), last.getChangedByUserId());
        assertEquals(TaskStatusHistory.Source.INTERNAL, last.getSource());
    }

    @Test
    void adminReopensANewFeedbackRoundFromA4() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A4);

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/feedback-done")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A3));
    }

    @Test
    void theAssigneeCannotCloseTheFeedbackSession() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/feedback-done")
                        .with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1287));
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus());
    }

    @Test
    void feedbackCannotBeClosedOutsideTheInternalReviewRound() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/feedback-done")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1288));
    }

    // ================================================================================ C2 confirm-complete

    @Test
    void adminCompletesATaskFromA5() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        Task t = reload(s.task());
        t.setClientReview("AWAITING");
        t.setDeadline(LocalDateTime.now().plusDays(2).withNano(0));
        taskRepository.save(t);
        approve(s.asset());

        mockMvc.perform(post("/api/v1/review/tasks/" + s.task().getId() + "/confirm-complete")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.COMPLETED));

        Task task = reload(s.task());
        assertEquals(TaskStatusCatalog.COMPLETED, task.getStatus());
        assertNull(task.getDeadline(), "F04 D2: vào Hoàn tất xoá deadline");
        assertEquals("AWAITING", task.getClientReview(), "nhánh Hoàn tất của Java không đụng clientReview");
        assertEquals(TaskStatusCatalog.REVIEW_A5, lastHistory(task).getFromStatus());
        List<ReviewActivity> completed = activitiesOfTask(task, ReviewActivityTypes.TASK_COMPLETED_FROM_ASSET);
        assertEquals(1, completed.size());
        assertEquals(TaskStatusCatalog.REVIEW_A5, meta(completed.get(0)).get("fromStatus"));
        assertEquals(1, notificationsTitled(s.editor(), COMPLETED_TITLE).size(), "assignee nhận đúng một thông báo hoàn tất");
    }

    @Test
    void confirmingCompletionTwiceIsANoOp() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        approve(s.asset());
        String url = "/api/v1/review/tasks/" + s.task().getId() + "/confirm-complete";

        mockMvc.perform(post(url).with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk());
        int historyAfterFirst = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId()).size();
        int versionAfterFirst = reload(s.task()).getVersion();

        mockMvc.perform(post(url).with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.COMPLETED));

        // Q-RV-9: không lật, không thư, không activity lần hai.
        assertEquals(historyAfterFirst, taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(s.task().getId()).size());
        assertEquals(versionAfterFirst, reload(s.task()).getVersion());
        assertEquals(1, notificationsTitled(s.editor(), COMPLETED_TITLE).size());
        assertEquals(1, activitiesOfTask(reload(s.task()), ReviewActivityTypes.TASK_COMPLETED_FROM_ASSET).size());
    }

    @Test
    void completionNeedsAnApprovedAsset() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);

        mockMvc.perform(post("/api/v1/review/tasks/" + s.task().getId() + "/confirm-complete")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1289));
    }

    @Test
    void completionFollowsTheStateDiagramPredecessors() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A3);
        approve(s.asset());

        mockMvc.perform(post("/api/v1/review/tasks/" + s.task().getId() + "/confirm-complete")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1290));
        assertEquals(TaskStatusCatalog.REVIEW_A3, reload(s.task()).getStatus());
    }

    @Test
    void onlyAnAdminCanComplete() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        approve(s.asset());

        mockMvc.perform(post("/api/v1/review/tasks/" + s.task().getId() + "/confirm-complete")
                        .with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1130));
    }

    /**
     * RV J1: guard quyền chạy TRƯỚC câu tra "có asset đã duyệt" (javadoc {@code confirmTaskComplete}). Bản C đặt ngược nên MEMBER
     * nhận 1289 khi chưa duyệt và 1130 khi đã duyệt — dò được trạng thái duyệt của task. Nay hai trường hợp cùng một câu trả lời.
     */
    @Test
    void aNonAdminCannotProbeWhetherATaskHasAnApprovedAsset() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        String url = "/api/v1/review/tasks/" + s.task().getId() + "/confirm-complete";

        mockMvc.perform(post(url).with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1130));
        approve(s.asset());
        mockMvc.perform(post(url).with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1130));
    }

    @Test
    void aForeignUserGetsTheSameAnswerAsForAMissingTask() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        approve(s.asset());
        User stranger = newUser("stranger");

        mockMvc.perform(post("/api/v1/review/tasks/" + s.task().getId() + "/confirm-complete")
                        .with(csrf()).header("Authorization", bearerFor(stranger)))
                .andExpect(jsonPath("$.code").value(1125));
        mockMvc.perform(post("/api/v1/review/tasks/" + UUID.randomUUID() + "/confirm-complete")
                        .with(csrf()).header("Authorization", bearerFor(stranger)))
                .andExpect(jsonPath("$.code").value(1125));
    }

    // ================================================================================ C3 asset status

    @Test
    void statusOptionsAreTheWritableTaskStatusesInCatalogOrder() throws Exception {
        User user = newUser("reader");
        MvcResult result = mockMvc.perform(get("/api/v1/review/statuses").header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        assertEquals(13, data.size());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, data.get(0).asString());
        assertEquals(TaskStatusCatalog.REVIEW_A7, data.get(12).asString());
        for (JsonNode option : data) {
            String value = option.asString();
            assertTrue(TaskStatusCatalog.isValidStatus(value), value);
            assertFalse(TaskStatusCatalog.ASSIGNED_LEGACY.equals(value) || TaskStatusCatalog.CANCELLED_LEGACY.equals(value),
                    "không mời chọn chính tả di sản: " + value);
        }
    }

    @Test
    void anyMemberSetsTheAssetStatusAndItIsRecorded() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        int before = assetRepository.findById(s.asset().getId()).orElseThrow().getRowVersion();

        putStatus(s.asset(), s.editor(), TaskStatusCatalog.COMPLETED, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.statusId").value(TaskStatusCatalog.COMPLETED))
                .andExpect(jsonPath("$.data.rowVersion").value(before + 1));

        // Không đổi gì ⇒ không bump, không activity.
        putStatus(s.asset(), s.editor(), TaskStatusCatalog.COMPLETED, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rowVersion").value(before + 1));

        List<ReviewActivity> changes = activitiesOfAsset(s, ReviewActivityTypes.ASSET_STATUS_CHANGED);
        assertEquals(1, changes.size());
        assertNull(meta(changes.get(0)).get("fromStatus"));
        assertEquals(TaskStatusCatalog.COMPLETED, meta(changes.get(0)).get("toStatus"));
        assertEquals(TaskStatusCatalog.REVIEW_A2, reload(s.task()).getStatus(), "status asset KHÔNG đụng Task");
    }

    @Test
    void assetStatusRejectsUnknownValuesStaleVersionsAndStrangers() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);

        putStatus(s.asset(), s.editor(), "Không có status này", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1291));
        putStatus(s.asset(), s.editor(), TaskStatusCatalog.COMPLETED, 999)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1292));
        putStatus(s.asset(), newUser("foreign"), TaskStatusCatalog.COMPLETED, null)
                .andExpect(jsonPath("$.code").value(1144));
        assertNull(assetRepository.findById(s.asset().getId()).orElseThrow().getStatusId());
    }

    // ================================================================================ C4 resolve

    @Test
    void resolvingKeepsTheFirstResolverAndReopeningClearsIt() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        ReviewComment root = comment(s.version(), s.admin(), null);
        String url = "/api/v1/review/comments/" + root.getId() + "/resolve";

        mockMvc.perform(post(url).with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resolvedById").value(s.editor().getId()));
        // Q-RV-7: người thứ hai bấm resolve không ghi đè người đầu tiên.
        mockMvc.perform(post(url).with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resolvedById").value(s.editor().getId()));

        mockMvc.perform(delete(url).with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk());
        ReviewComment reopened = commentRepository.findById(root.getId()).orElseThrow();
        assertNull(reopened.getResolvedAt());
        assertNull(reopened.getResolvedById());
    }

    @Test
    void aReplyCannotBeResolvedOnItsOwn() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        ReviewComment root = comment(s.version(), s.admin(), null);
        ReviewComment reply = comment(s.version(), s.editor(), root.getId());

        mockMvc.perform(post("/api/v1/review/comments/" + reply.getId() + "/resolve")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1293));
    }

    @Test
    void resolvingACommentOfAnotherWorkspaceLooksLikeAMissingComment() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        ReviewComment root = comment(s.version(), s.admin(), null);

        mockMvc.perform(post("/api/v1/review/comments/" + root.getId() + "/resolve")
                        .with(csrf()).header("Authorization", bearerFor(newUser("outsider"))))
                .andExpect(jsonPath("$.code").value(1144));
        assertNull(commentRepository.findById(root.getId()).orElseThrow().getResolvedAt());
    }

    // ================================================================================ C5 Copy link khách

    @Test
    void copyClientLinkReturnsTheTasksClientBoardAndReusesIt() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        String url = "/api/v1/review/assets/" + s.asset().getId() + "/share";

        MvcResult first = mockMvc.perform(post(url).with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value(CLIENT_BOARD))
                .andExpect(jsonPath("$.data.taskId").value(s.task().getId()))
                .andReturn();
        ShareLink board = shareLinkRepository
                .findByTaskIdAndNameAndRevokedAtIsNull(s.task().getId(), CLIENT_BOARD).orElseThrow();
        JsonNode share = dataOf(first);
        assertEquals(board.getId(), share.path("id").asString());
        assertTrue(share.path("url").asString().endsWith("/r/" + board.getSlug()), share.path("url").asString());

        mockMvc.perform(post(url).with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(board.getId()));
    }

    /**
     * Once sent, whoever may see the cut gets the very link the client got — never a second one. Editor scope: that
     * is the task's own editor; another editor of the workspace (no task here) can't see the file, so gets the
     * generic REVIEW_ACCESS_DENIED and no link is minted for them.
     */
    @Test
    void theTasksEditorGetsTheSameLinkThatApproveSendSentToTheClientButABystanderEditorDoesNot() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        User bystander = newUser("bystander");
        addMember(s.workspace(), bystander, WorkspaceRole.MEMBER);

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/approve-send")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk());
        ShareLink sent = shareLinkRepository
                .findByTaskIdAndNameAndRevokedAtIsNull(s.task().getId(), CLIENT_BOARD).orElseThrow();

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/share")
                        .with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(sent.getId()));
        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/share")
                        .with(csrf()).header("Authorization", bearerFor(bystander)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1144));
        assertEquals(1, shareLinkRepository.findAll().stream()
                .filter(l -> s.task().getId().equals(l.getTaskId()))
                .count(), "một task, một link khách");
    }

    @Test
    void aStrangerCannotCopyTheClientLink() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/share")
                        .with(csrf()).header("Authorization", bearerFor(newUser("outsider"))))
                .andExpect(jsonPath("$.code").value(1144));
        assertTrue(shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(s.task().getId(), CLIENT_BOARD).isEmpty());
    }

    // ================================================================================ C6 hai lỗi thật của hai hành động cũ

    /** RV-5: feedback nằm trên v1, editor đã up v2 (head đổi) rồi mới bấm "Đã sửa xong". */
    @Test
    void confirmFixClosesTheRoundOnEveryVersionOfTheAsset() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A3);
        ReviewComment onV1 = comment(s.version(), s.admin(), null);
        newReadyVersion(s.workspace(), s.asset(), s.editor(), 2);

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/confirm-fix")
                        .with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A4));

        assertNotNull(commentRepository.findById(onV1.getId()).orElseThrow().getResolvedAt(),
                "comment của vòng trước (trên v1) phải được đóng dù head đã là v2");
    }

    /** RV-20 — và hành vi Java của bridge: productLink trỏ vào link CLIENT_BOARD, kể cả khi nhân viên đã nhập link khác. */
    @Test
    void approveSendRecordsItsActivityAndPointsTheProductLinkAtTheClientBoard() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        Task t = reload(s.task());
        t.setProductLink("https://drive.google.com/file/d/abc123/view");
        taskRepository.save(t);

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/approve-send")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk());

        Task after = reload(s.task());
        ShareLink board = shareLinkRepository
                .findByTaskIdAndNameAndRevokedAtIsNull(s.task().getId(), CLIENT_BOARD).orElseThrow();
        assertTrue(after.getProductLink().endsWith("/r/" + board.getSlug()), after.getProductLink());
        assertEquals("AWAITING", after.getClientReview());
        assertEquals(1, activitiesOfTask(after, ReviewActivityTypes.TASK_SENT_TO_CLIENT).size(),
                "RV-20: dòng activity không được bị clear() nuốt");
        assertTrue(statusChangedFor(s.editor()).isEmpty(), "approve-send của Java không báo assignee");
    }

    @Test
    void anAdminConfirmingOnBehalfOfTheEditorNotifiesTheOtherAdminsOnly() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A6);
        User otherAdmin = newUser("other-admin");
        addMember(s.workspace(), otherAdmin, WorkspaceRole.ADMIN);

        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/confirm-fix")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A7));

        assertEquals(1, notificationsTitled(otherAdmin, FIX_CONFIRMED_TITLE).size());
        assertTrue(notificationsTitled(s.admin(), FIX_CONFIRMED_TITLE).isEmpty(), "actor không tự báo mình");
        assertTrue(statusChangedFor(s.editor()).isEmpty(), "MEMBER không phải admin; Java không báo assignee");
    }

    // ================================================================================ C7 lịch sử trạng thái

    @Test
    void statusHistoryListsAssetStatusChangesAndCompletionOldestFirst() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5);
        putStatus(s.asset(), s.editor(), TaskStatusCatalog.COMPLETED, null).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/review/tasks/" + s.task().getId() + "/confirm-complete")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk());

        MvcResult result = mockMvc.perform(get("/api/v1/review/assets/" + s.asset().getId() + "/status-history")
                        .header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode entries = dataOf(result);
        assertEquals(2, entries.size());
        assertEquals(ReviewActivityTypes.ASSET_STATUS_CHANGED, entries.get(0).path("type").asString());
        assertEquals(s.editor().getId(), entries.get(0).path("actorUserId").asString());
        assertEquals(TaskStatusCatalog.COMPLETED, entries.get(0).path("meta").path("toStatus").asString());
        assertEquals(ReviewActivityTypes.TASK_COMPLETED_FROM_ASSET, entries.get(1).path("type").asString());
        assertEquals(s.admin().getId(), entries.get(1).path("actorUserId").asString());
    }

    /**
     * VX-R12 — the history is what the review page's History tab reads, so the send has to be in it: without that line
     * the list would show the client's verdict with no sign of when the cut reached them.
     */
    @Test
    void statusHistoryIncludesTheMomentTheCutWentToTheClient() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2);
        mockMvc.perform(post("/api/v1/review/assets/" + s.asset().getId() + "/approve-send")
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk());

        MvcResult result = mockMvc.perform(get("/api/v1/review/assets/" + s.asset().getId() + "/status-history")
                        .header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode entries = dataOf(result);
        assertEquals(1, entries.size());
        assertEquals(ReviewActivityTypes.TASK_SENT_TO_CLIENT, entries.get(0).path("type").asString());
        assertEquals(s.admin().getId(), entries.get(0).path("actorUserId").asString());
    }

    // ================================================================================ fixtures

    private record Scene(Workspace workspace, User admin, User editor, Task task,
                         ReviewFolder folder, ReviewAsset asset, ReviewVersion version) {
    }

    /** Workspace + admin (ADMIN) + editor (MEMBER, assignee) + task ở {@code taskStatus} + folder + asset + v1 READY. */
    private Scene scene(String taskStatus) {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID())
                .status(taskStatus)
                .workspaceId(workspace.getId())
                .assigneeId(editor.getId())
                .value(BigDecimal.ZERO)
                .build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder()
                .workspaceId(workspace.getId())
                .name("root")
                .path("/")
                .depth(0)
                .systemKey("root:" + UUID.randomUUID())
                .taskId(task.getId())
                .build());
        ReviewAsset asset = newAsset(workspace, folder, task.getId(), editor);
        ReviewVersion version = newReadyVersion(workspace, asset, editor, 1);
        return new Scene(workspace, admin, editor, task, folder,
                assetRepository.findById(asset.getId()).orElseThrow(), version);
    }

    private ReviewAsset newAsset(Workspace workspace, ReviewFolder folder, String taskId, User creator) {
        return assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId())
                .workspaceId(workspace.getId())
                .taskId(taskId)
                .name("asset_" + UUID.randomUUID())
                .mediaKind(ReviewMediaKind.VIDEO)
                .createdById(creator.getId())
                .build());
    }

    /** Version READY số {@code versionNumber}, trở thành head của asset. */
    private ReviewVersion newReadyVersion(Workspace workspace, ReviewAsset asset, User uploader, int versionNumber) {
        ReviewVersion version = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId())
                .versionNumber(versionNumber)
                .workspaceId(workspace.getId())
                .fileName("v" + versionNumber + ".mp4")
                .mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4")
                .sizeBytes(1024L)
                .pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(uploader.getId())
                .build());
        ReviewAsset fresh = assetRepository.findById(asset.getId()).orElseThrow();
        fresh.setCurrentVersionId(version.getId());
        assetRepository.save(fresh);
        return version;
    }

    private ReviewComment comment(ReviewVersion version, User author, String parentId) {
        return commentRepository.save(ReviewComment.builder()
                .versionId(version.getId())
                .body("góp ý")
                .authorId(author.getId())
                .internal(true)
                .parentId(parentId)
                .build());
    }

    /** Đặt status "đã duyệt" lên asset — điều kiện của confirm-complete. */
    private void approve(ReviewAsset asset) {
        ReviewAsset fresh = assetRepository.findById(asset.getId()).orElseThrow();
        fresh.setStatusId(TaskStatusCatalog.COMPLETED);
        assetRepository.save(fresh);
    }

    private LocalDateTime withDeadline(Task task) {
        LocalDateTime deadline = LocalDateTime.now().plusDays(1).withNano(0);
        Task fresh = reload(task);
        fresh.setDeadline(deadline);
        taskRepository.save(fresh);
        return deadline;
    }

    private ResultActions putStatus(ReviewAsset asset, User caller, String statusId, Integer expectedRowVersion)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("statusId", statusId);
        body.put("expectedRowVersion", expectedRowVersion);
        return mockMvc.perform(put("/api/v1/review/assets/" + asset.getId() + "/status")
                .with(csrf())
                .header("Authorization", bearerFor(caller))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private TaskStatusHistory lastHistory(Task task) {
        List<TaskStatusHistory> history = taskStatusHistoryRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertFalse(history.isEmpty(), "chưa có dòng lịch sử nào");
        return history.get(history.size() - 1);
    }

    private List<ReviewActivity> activitiesOfTask(Task task, String type) {
        return activityRepository.findAll().stream()
                .filter(a -> task.getId().equals(a.getTaskId()) && type.equals(a.getType()))
                .collect(Collectors.toList());
    }

    private List<ReviewActivity> activitiesOfAsset(Scene scene, String type) {
        return activityRepository.findAll().stream()
                .filter(a -> scene.asset().getId().equals(a.getAssetId()) && type.equals(a.getType()))
                .collect(Collectors.toList());
    }

    private static Map<?, ?> meta(ReviewActivity activity) {
        return activity.getMeta() instanceof Map<?, ?> m ? m : Map.of();
    }

    private List<Notification> statusChangedFor(User user) {
        return notificationRepository.findAll().stream()
                .filter(n -> user.getId().equals(n.getUserId()))
                .filter(n -> n.getType() == NotificationType.TASK_STATUS_CHANGED)
                .collect(Collectors.toList());
    }

    private List<Notification> notificationsTitled(User user, String title) {
        return statusChangedFor(user).stream()
                .filter(n -> title.equals(n.getTitle()))
                .collect(Collectors.toList());
    }

    private JsonNode dataOf(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix) {
        String username = prefix + "_" + UUID.randomUUID();
        return userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private Workspace newWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
    }

    private void addMember(Workspace workspace, User user, WorkspaceRole role) {
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(workspace.getId()).role(role).build());
    }
}
