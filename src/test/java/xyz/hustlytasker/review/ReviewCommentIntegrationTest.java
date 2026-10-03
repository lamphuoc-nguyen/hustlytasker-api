package xyz.hustlytasker.review;

import org.junit.jupiter.api.BeforeEach;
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
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.CommentAttachmentRepository;
import xyz.hustlytasker.review.repository.CommentReactionRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.scheduler.CommentAttachmentJanitor;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.task.entity.Task;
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
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * RV Giai đoạn D — comment đầy đủ phía nhân viên: msg#11 (D3), RV-4 (cha hợp lệ, cả phía khách), sửa/xoá (D4), reaction
 * (D5), ảnh đính kèm + janitor mồ côi (D6). Đi endpoint thật, kiểm hệ quả trên DB và trên {@link FakeR2Storage}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewCommentIntegrationTest {

    private static final int VIDEO_DURATION_MS = 60_000;
    private static final byte[] PNG_HEAD = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D, 'I', 'H', 'D', 'R'};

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
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewCommentRepository commentRepository;
    @Autowired private CommentAttachmentRepository attachmentRepository;
    @Autowired private CommentReactionRepository reactionRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private CommentAttachmentJanitor janitor;

    @BeforeEach
    void resetFakes() {
        fakeR2Storage.reset();
    }

    // ================================================================================ D3 msg#11

    @Test
    void aCommentWithOnlyAnAnnotationIsAccepted() throws Exception {
        Scene s = scene();
        Map<String, Object> body = new HashMap<>();
        body.put("timecodeMs", 3000);
        body.put("annotation", Map.of("shapes", List.of(Map.of("type", "rect", "x", 0.1, "y", 0.2, "w", 0.3, "h", 0.1))));

        postComment(s.version(), s.editor(), body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.body").value(""))
                .andExpect(jsonPath("$.data.annotation.shapes[0].type").value("rect"))
                .andExpect(jsonPath("$.data.attachments").isEmpty())
                .andExpect(jsonPath("$.data.reactions").isEmpty());
        assertEquals(1, reload(s.version()).getCommentCount());
    }

    @Test
    void aRangedFreehandDrawingIsAcceptedAndAnOversizedOneRejected() throws Exception {
        Scene s = scene();
        // The Velox review page's shape: a section (timecode + duration) with freehand strokes in 0..1 frame space.
        Map<String, Object> drawing = Map.of("kind", "freehand", "v", 1, "strokes",
                List.of(Map.of("color", "#ef4444", "width", 0.006, "points", List.of(List.of(0.1, 0.2), List.of(0.4, 0.5)))));
        Map<String, Object> ranged = new HashMap<>();
        ranged.put("body", "Tighten the opening");
        ranged.put("timecodeMs", 1000);
        ranged.put("durationMs", 2000);
        ranged.put("annotation", drawing);
        postComment(s.version(), s.editor(), ranged)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.durationMs").value(2000))
                .andExpect(jsonPath("$.data.annotation.strokes[0].points[1][0]").value(0.4));

        // Over 64 KB serialized: refused before anything is written (1367), the counter untouched.
        List<List<Double>> points = new java.util.ArrayList<>();
        for (int i = 0; i < 6000; i++) {
            points.add(List.of(0.123456789, 0.987654321));
        }
        Map<String, Object> huge = new HashMap<>();
        huge.put("timecodeMs", 1000);
        huge.put("annotation", Map.of("kind", "freehand", "v", 1, "strokes",
                List.of(Map.of("color", "#ef4444", "width", 0.006, "points", points))));
        postComment(s.version(), s.editor(), huge)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1367));
        assertEquals(1, reload(s.version()).getCommentCount());
    }

    @Test
    void aCommentWithNeitherBodyNorAnnotationNorAttachmentIsRejected() throws Exception {
        Scene s = scene();

        postComment(s.version(), s.editor(), Map.of("body", "   ", "timecodeMs", 1000))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1294));
        assertEquals(0, reload(s.version()).getCommentCount());
    }

    @Test
    void aTimecodeOutsideTheVideoIsRejected() throws Exception {
        Scene s = scene();

        postComment(s.version(), s.editor(), Map.of("body", "muộn quá", "timecodeMs", VIDEO_DURATION_MS + 1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1295));
        postComment(s.version(), s.editor(), Map.of("body", "âm", "timecodeMs", -1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1295));
        // Đúng mép cuối vẫn hợp lệ.
        postComment(s.version(), s.editor(), Map.of("body", "cuối video", "timecodeMs", VIDEO_DURATION_MS))
                .andExpect(status().isCreated());
    }

    // ================================================================================ RV-4

    @Test
    void aReplyMustPointAtALiveRootCommentOfTheSameVersion() throws Exception {
        Scene s = scene();
        ReviewComment root = comment(s.version(), s.admin(), null);
        ReviewComment reply = comment(s.version(), s.editor(), root.getId());
        ReviewVersion other = newReadyVersion(s.workspace(), s.asset(), s.editor(), 2);
        ReviewComment onOther = comment(other, s.admin(), null);
        ReviewComment deleted = comment(s.version(), s.admin(), null);
        deleted.setDeletedAt(LocalDateTime.now());
        commentRepository.save(deleted);

        for (String badParent : List.of(onOther.getId(), reply.getId(), deleted.getId(), UUID.randomUUID().toString())) {
            postComment(s.version(), s.editor(), Map.of("body", "reply", "parentId", badParent))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(1296));
        }
        postComment(s.version(), s.editor(), Map.of("body", "reply", "parentId", root.getId()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.parentId").value(root.getId()))
                .andExpect(jsonPath("$.data.internal").value(true));
    }

    @Test
    void aStaffReplyToAGuestCommentIsPublicAndAGuestCannotReplyToAnInternalOne() throws Exception {
        Scene s = scene();
        ShareLink share = shareLinkFor(s);
        String guestRootId = dataOf(postGuestComment(share, s.version(), Map.of("body", "khách góp ý"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.internal").value(false))
                .andReturn()).path("id").asString();

        // Reply nằm trong luồng của cha: cha công khai ⇒ reply công khai, khách thấy được.
        postComment(s.version(), s.admin(), Map.of("body", "đã ghi nhận", "parentId", guestRootId))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.internal").value(false));

        // Khách reply vào comment nội bộ ⇒ 1296, cùng mã với "không tồn tại" — không lộ comment nội bộ có thật.
        ReviewComment internalRoot = comment(s.version(), s.admin(), null);
        postGuestComment(share, s.version(), Map.of("body", "tôi thấy hết", "parentId", internalRoot.getId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1296));
        assertTrue(commentRepository.findLiveReplyIds(internalRoot.getId()).isEmpty());
    }

    // ================================================================================ D4

    @Test
    void onlyTheAuthorEditsACommentAndTheEditIsStamped() throws Exception {
        Scene s = scene();
        ReviewComment mine = comment(s.version(), s.editor(), null);

        mockMvc.perform(patch("/api/v1/review/comments/" + mine.getId())
                        .with(csrf()).header("Authorization", bearerFor(s.admin()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "admin sửa"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1301));

        mockMvc.perform(patch("/api/v1/review/comments/" + mine.getId())
                        .with(csrf()).header("Authorization", bearerFor(s.editor()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "  tôi sửa  "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.body").value("tôi sửa"))
                .andExpect(jsonPath("$.data.editedAt").isNotEmpty());
        assertEquals("tôi sửa", commentRepository.findById(mine.getId()).orElseThrow().getBody());
    }

    @Test
    void anAdminDeletingARootCommentRemovesItsRepliesAndTheCounterFollows() throws Exception {
        Scene s = scene();
        ReviewComment root = comment(s.version(), s.editor(), null);
        ReviewComment reply1 = comment(s.version(), s.admin(), root.getId());
        ReviewComment reply2 = comment(s.version(), s.editor(), root.getId());
        ReviewComment unrelated = comment(s.version(), s.editor(), null);
        setCommentCount(s.version(), 4);

        mockMvc.perform(delete("/api/v1/review/comments/" + root.getId())
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.removed").value(3));

        assertNotNull(commentRepository.findById(root.getId()).orElseThrow().getDeletedAt());
        assertNotNull(commentRepository.findById(reply1.getId()).orElseThrow().getDeletedAt());
        assertNotNull(commentRepository.findById(reply2.getId()).orElseThrow().getDeletedAt());
        assertNull(commentRepository.findById(unrelated.getId()).orElseThrow().getDeletedAt());
        assertEquals(1, reload(s.version()).getCommentCount());

        // Đã xoá thì không còn nhìn thấy để xoá lần hai — và lượt xoá chồng nhau ở tầng repository trừ đúng 0.
        mockMvc.perform(delete("/api/v1/review/comments/" + root.getId())
                        .with(csrf()).header("Authorization", bearerFor(s.admin())))
                .andExpect(jsonPath("$.code").value(1144));
        assertEquals(0, commentRepository.softDeleteByIds(List.of(root.getId(), reply1.getId(), reply2.getId()), LocalDateTime.now()));
        assertEquals(1, reload(s.version()).getCommentCount());

        mockMvc.perform(get("/api/v1/review/versions/" + s.version().getId() + "/comments")
                        .header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(unrelated.getId()));
    }

    @Test
    void aMemberDeletesOnlyTheirOwnCommentsAndAReplyDeletesJustItself() throws Exception {
        Scene s = scene();
        ReviewComment root = comment(s.version(), s.admin(), null);
        ReviewComment reply = comment(s.version(), s.editor(), root.getId());
        setCommentCount(s.version(), 2);

        // The editor sees the file (their task's) but not as author or admin: 1302. A member without the task doesn't
        // even see the comment — see anEditorWithoutTheTaskCannotTouchTheFilesComments.
        mockMvc.perform(delete("/api/v1/review/comments/" + root.getId())
                        .with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1302));

        mockMvc.perform(delete("/api/v1/review/comments/" + reply.getId())
                        .with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.removed").value(1));
        assertNull(commentRepository.findById(root.getId()).orElseThrow().getDeletedAt());
        assertEquals(1, reload(s.version()).getCommentCount());
    }

    /**
     * Editor scope: a MEMBER with no task on the file can't read its comments, so every write by comment id (resolve,
     * reopen, edit, delete, react, un-react) answers 1144 like a missing comment — even on a comment they wrote while
     * the task was still theirs — and nothing changes.
     */
    @Test
    void anEditorWithoutTheTaskCannotTouchTheFilesComments() throws Exception {
        Scene s = scene();
        User former = newUser("former");
        addMember(s.workspace(), former, WorkspaceRole.MEMBER);
        ReviewComment root = comment(s.version(), s.admin(), null);
        ReviewComment own = comment(s.version(), former, null);
        String ownBody = own.getBody();
        ReviewComment resolved = comment(s.version(), s.admin(), null);
        resolved.setResolvedAt(LocalDateTime.now());
        resolved.setResolvedById(s.admin().getId());
        commentRepository.save(resolved);
        setCommentCount(s.version(), 3);
        react("/api/v1/review/comments/" + root.getId() + "/reactions", s.admin(), "👍").andExpect(status().isOk());

        // The read side already says "not found" — the write side must match it.
        mockMvc.perform(get("/api/v1/review/versions/" + s.version().getId() + "/comments")
                        .header("Authorization", bearerFor(former)))
                .andExpect(jsonPath("$.code").value(1144));

        String c = "/api/v1/review/comments/";
        mockMvc.perform(post(c + root.getId() + "/resolve").with(csrf()).header("Authorization", bearerFor(former)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1144));
        mockMvc.perform(delete(c + resolved.getId() + "/resolve").with(csrf()).header("Authorization", bearerFor(former)))
                .andExpect(jsonPath("$.code").value(1144));
        mockMvc.perform(patch(c + own.getId()).with(csrf()).header("Authorization", bearerFor(former))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "sửa lén"))))
                .andExpect(jsonPath("$.code").value(1144));
        mockMvc.perform(delete(c + own.getId()).with(csrf()).header("Authorization", bearerFor(former)))
                .andExpect(jsonPath("$.code").value(1144));
        react(c + root.getId() + "/reactions", former, "👀").andExpect(jsonPath("$.code").value(1144));
        mockMvc.perform(delete(c + root.getId() + "/reactions/" + "👍").with(csrf())
                        .header("Authorization", bearerFor(former)))
                .andExpect(jsonPath("$.code").value(1144));

        assertNull(commentRepository.findById(root.getId()).orElseThrow().getResolvedAt());
        assertNotNull(commentRepository.findById(resolved.getId()).orElseThrow().getResolvedAt());
        ReviewComment ownNow = commentRepository.findById(own.getId()).orElseThrow();
        assertEquals(ownBody, ownNow.getBody());
        assertNull(ownNow.getDeletedAt());
        assertEquals(3, reload(s.version()).getCommentCount());
        assertEquals(1, reactionRepository.findByCommentId(root.getId()).size());

        // The assignee still works on the same comment.
        mockMvc.perform(post(c + root.getId() + "/resolve").with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resolvedById").value(s.editor().getId()));
    }

    // ================================================================================ D5

    @Test
    void reactionsCountOncePerPersonAndEmojiAndCanBeWithdrawn() throws Exception {
        Scene s = scene();
        ReviewComment root = comment(s.version(), s.admin(), null);
        String url = "/api/v1/review/comments/" + root.getId() + "/reactions";

        react(url, s.editor(), "👍").andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].emoji").value("👍"))
                .andExpect(jsonPath("$.data[0].count").value(1))
                .andExpect(jsonPath("$.data[0].reactedByMe").value(true));
        react(url, s.editor(), "👍").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].count").value(1));
        react(url, s.admin(), "👍").andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].count").value(2))
                .andExpect(jsonPath("$.data[0].reactedByMe").value(true));
        // Emoji nhiều code point (tông da) hợp lệ; chữ thường thì không.
        react(url, s.admin(), "👍🏽").andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        react(url, s.admin(), "abc").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1303));

        mockMvc.perform(get("/api/v1/review/versions/" + s.version().getId() + "/comments")
                        .header("Authorization", bearerFor(s.editor())))
                .andExpect(jsonPath("$.data[0].reactions[0].count").value(2))
                .andExpect(jsonPath("$.data[0].reactions[0].reactedByMe").value(true))
                .andExpect(jsonPath("$.data[0].reactions[1].reactedByMe").value(false));

        mockMvc.perform(delete(url + "/" + "👍").with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].count").value(1))
                .andExpect(jsonPath("$.data[0].reactedByMe").value(false));
        // Gỡ thứ mình chưa bấm: trả nguyên trạng.
        mockMvc.perform(delete(url + "/" + "👍").with(csrf()).header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].count").value(1));
    }

    // ================================================================================ D6

    @Test
    void anAttachmentGoesInitiatePutClaimAndRawAndCanBeClaimedOnlyOnce() throws Exception {
        Scene s = scene();
        JsonNode ticket = initiate(s, s.editor(), "shot.png", "image/png", 1234).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.mimeType").value("image/png"))
                .andExpect(jsonPath("$.data.putUrl").isNotEmpty())
                .andReturn().getResponse().getContentAsString().transform(this::parseData);
        String attachmentId = ticket.path("attachmentId").asString();
        String key = attachmentKey(s, s.editor(), attachmentId, "shot.png");
        fakeR2Storage.putForTest(key, pngOf(2048), "image/png");

        Map<String, Object> attachment = attachmentInput(attachmentId, "shot.png", "image/png");
        MvcResult created = postComment(s.version(), s.editor(), Map.of("body", "xem ảnh", "attachments", List.of(attachment)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.attachments.length()").value(1))
                .andExpect(jsonPath("$.data.attachments[0].id").value(attachmentId))
                .andExpect(jsonPath("$.data.attachments[0].sizeBytes").value(2048))
                .andExpect(jsonPath("$.data.attachments[0].url").value("/api/v1/review/comment-attachments/" + attachmentId + "/raw"))
                .andReturn();
        String commentId = dataOf(created).path("id").asString();
        assertEquals(commentId, attachmentRepository.findById(attachmentId).orElseThrow().getCommentId());

        // AF A1.4 (D-AF-2, OPEN_ITEMS N43 (1)): claim copy server-side sang key cuối rồi xoá key staging — vé PUT còn
        // hạn (1 giờ) không còn chạm được bản đang phục vụ. Trước bản vá, PUT lại lên cùng key là tráo ảnh mọi người đang xem.
        String servedKey = attachmentRepository.findById(attachmentId).orElseThrow().getR2Key();
        assertNotEquals(key, servedKey, "key phục vụ phải khác key mà vé PUT trỏ vào");
        assertTrue(fakeR2Storage.exists(servedKey));
        assertFalse(fakeR2Storage.exists(key), "key staging phải bị xoá — không để lại bản thứ hai tính tiền");
        fakeR2Storage.putForTest(key, pngOf(9999), "image/png");
        assertEquals(2048, fakeR2Storage.headObject(servedKey).orElseThrow().sizeBytes(), "PUT lại lên key cũ không đổi bản phục vụ");

        mockMvc.perform(get("/api/v1/review/comment-attachments/" + attachmentId + "/raw")
                        .header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString(servedKey)));

        // Q-RV-8: gắn lần hai ⇒ 1300 và không có comment nửa chừng nào được tạo.
        int before = reload(s.version()).getCommentCount();
        postComment(s.version(), s.editor(), Map.of("body", "lại", "attachments", List.of(attachment)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1300));
        assertEquals(before, reload(s.version()).getCommentCount());
        assertEquals(commentId, attachmentRepository.findById(attachmentId).orElseThrow().getCommentId(),
                "ảnh vẫn thuộc comment đầu, không bị comment sau cướp");

        mockMvc.perform(get("/api/v1/review/versions/" + s.version().getId() + "/comments")
                        .header("Authorization", bearerFor(s.admin())))
                .andExpect(jsonPath("$.data[0].attachments[0].fileName").value("shot.png"));
    }

    @Test
    void attachmentClaimsRejectMissingOversizedAndNonImageObjectsAndStrangersCannotReadRaw() throws Exception {
        Scene s = scene();

        // Chưa PUT.
        postComment(s.version(), s.editor(), Map.of("body", "x",
                        "attachments", List.of(attachmentInput(UUID.randomUUID().toString(), "a.png", "image/png"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1297));

        // Quá 10MB theo kích thước THẬT trên R2, dù client khai nhỏ.
        String big = UUID.randomUUID().toString();
        fakeR2Storage.putForTest(attachmentKey(s, s.editor(), big, "big.png"), pngOf(10 * 1024 * 1024 + 1), "image/png");
        postComment(s.version(), s.editor(), Map.of("body", "x", "attachments", List.of(attachmentInput(big, "big.png", "image/png"))))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value(1298));

        // Byte không phải ảnh dù mime khai là ảnh.
        String fake = UUID.randomUUID().toString();
        fakeR2Storage.putForTest(attachmentKey(s, s.editor(), fake, "fake.png"), "<script>alert(1)</script>".getBytes(), "image/png");
        postComment(s.version(), s.editor(), Map.of("body", "x", "attachments", List.of(attachmentInput(fake, "fake.png", "image/png"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1299));

        // Mime ngoài allowlist chặn ngay ở initiate.
        initiate(s, s.editor(), "logo.svg", "image/svg+xml", 100)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1299));
        initiate(s, s.editor(), "huge.png", "image/png", 11L * 1024 * 1024)
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value(1298));

        // Không có gì được ghi sau bốn cú trượt.
        assertEquals(0, reload(s.version()).getCommentCount());
        assertFalse(attachmentRepository.existsById(big));

        // /raw của người ngoài workspace: cùng mã với "không tồn tại".
        String ok = UUID.randomUUID().toString();
        fakeR2Storage.putForTest(attachmentKey(s, s.editor(), ok, "ok.png"), pngOf(100), "image/png");
        postComment(s.version(), s.editor(), Map.of("body", "x", "attachments", List.of(attachmentInput(ok, "ok.png", "image/png"))))
                .andExpect(status().isCreated());
        mockMvc.perform(get("/api/v1/review/comment-attachments/" + ok + "/raw")
                        .header("Authorization", bearerFor(newUser("stranger"))))
                .andExpect(jsonPath("$.code").value(1144));
        mockMvc.perform(get("/api/v1/review/comment-attachments/" + UUID.randomUUID() + "/raw")
                        .header("Authorization", bearerFor(s.admin())))
                .andExpect(jsonPath("$.code").value(1144));
    }

    @Test
    void theJanitorDeletesOrphansOlderThanADayAndKeepsClaimedAndFreshObjects() throws Exception {
        Scene s = scene();
        Instant old = Instant.now().minus(25, ChronoUnit.HOURS);

        String claimed = UUID.randomUUID().toString();
        String claimedKey = attachmentKey(s, s.editor(), claimed, "keep.png");
        fakeR2Storage.putForTest(claimedKey, pngOf(64), "image/png");
        postComment(s.version(), s.editor(), Map.of("body", "x", "attachments", List.of(attachmentInput(claimed, "keep.png", "image/png"))))
                .andExpect(status().isCreated());
        // Object đã gắn nhưng CŨ: phải giữ — cả key cuối (AF A1.4) lẫn một key staging còn sót cùng attachmentId.
        String servedKey = attachmentRepository.findById(claimed).orElseThrow().getR2Key();
        fakeR2Storage.putForTest(servedKey, pngOf(64), "image/png", old);
        fakeR2Storage.putForTest(claimedKey, pngOf(64), "image/png", old);

        String orphanOldKey = attachmentKey(s, s.editor(), UUID.randomUUID().toString(), "orphan.png");
        fakeR2Storage.putForTest(orphanOldKey, pngOf(64), "image/png", old);
        String orphanFreshKey = attachmentKey(s, s.editor(), UUID.randomUUID().toString(), "typing.png");
        fakeR2Storage.putForTest(orphanFreshKey, pngOf(64), "image/png");
        // Key không đúng hình dạng dưới tiền tố: bỏ qua, không xoá.
        fakeR2Storage.putForTest("review-attach/garbage", pngOf(8), "image/png", old);

        assertEquals(1, janitor.sweepOrphansNow());
        assertFalse(fakeR2Storage.exists(orphanOldKey));
        assertTrue(fakeR2Storage.exists(claimedKey));
        assertTrue(fakeR2Storage.exists(servedKey), "key cuối của ảnh đã gắn không bao giờ bị dọn");
        assertTrue(fakeR2Storage.exists(orphanFreshKey));
        assertTrue(fakeR2Storage.exists("review-attach/garbage"));
        assertEquals(0, janitor.sweepOrphansNow(), "lượt hai không còn gì để dọn");
    }

    // ================================================================================ fixtures

    private record Scene(Workspace workspace, User admin, User editor, Task task,
                         ReviewFolder folder, ReviewAsset asset, ReviewVersion version) {
    }

    /** Workspace + admin (ADMIN) + editor (MEMBER, assignee) + task A2 + folder + asset + v1 READY dài 60 giây. */
    private Scene scene() {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID())
                .status(TaskStatusCatalog.REVIEW_A2)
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
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId())
                .workspaceId(workspace.getId())
                .taskId(task.getId())
                .name("asset_" + UUID.randomUUID())
                .mediaKind(ReviewMediaKind.VIDEO)
                .createdById(editor.getId())
                .build());
        ReviewVersion version = newReadyVersion(workspace, asset, editor, 1);
        return new Scene(workspace, admin, editor, task, folder,
                assetRepository.findById(asset.getId()).orElseThrow(), version);
    }

    private ReviewVersion newReadyVersion(Workspace workspace, ReviewAsset asset, User uploader, int versionNumber) {
        ReviewVersion version = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId())
                .versionNumber(versionNumber)
                .workspaceId(workspace.getId())
                .fileName("v" + versionNumber + ".mp4")
                .mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4")
                .sizeBytes(1024L)
                .durationMs(VIDEO_DURATION_MS)
                .pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(uploader.getId())
                .build());
        ReviewAsset fresh = assetRepository.findById(asset.getId()).orElseThrow();
        fresh.setCurrentVersionId(version.getId());
        assetRepository.save(fresh);
        return version;
    }

    /** Link khách không mật khẩu, cho bình luận, chỉ chứa asset của cảnh. */
    private ShareLink shareLinkFor(Scene s) {
        ShareLink share = shareLinkRepository.save(ShareLink.builder()
                .slug("s-" + UUID.randomUUID()).workspaceId(s.workspace().getId()).createdById(s.admin().getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true).showAllVersions(false)
                .build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), share.getId(), s.asset().getId());
        return share;
    }

    private ReviewComment comment(ReviewVersion version, User author, String parentId) {
        return commentRepository.save(ReviewComment.builder()
                .versionId(version.getId())
                .body("góp ý " + UUID.randomUUID())
                .authorId(author.getId())
                .internal(true)
                .parentId(parentId)
                .build());
    }

    private void setCommentCount(ReviewVersion version, int count) {
        ReviewVersion fresh = reload(version);
        fresh.setCommentCount(count);
        versionRepository.save(fresh);
    }

    private ResultActions postComment(ReviewVersion version, User caller, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/review/versions/" + version.getId() + "/comments")
                .with(csrf())
                .header("Authorization", bearerFor(caller))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions postGuestComment(ShareLink share, ReviewVersion version, Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("versionId", version.getId());
        body.put("guestName", "Khách Test");
        body.put("guestEmail", "khach-" + UUID.randomUUID() + "@example.com");
        return mockMvc.perform(post("/api/v1/review/share/" + share.getSlug() + "/comments")
                .with(csrf())
                .header("X-Forwarded-For", "203.0.113." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions react(String url, User caller, String emoji) throws Exception {
        return mockMvc.perform(post(url)
                .with(csrf())
                .header("Authorization", bearerFor(caller))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("emoji", emoji))));
    }

    private ResultActions initiate(Scene s, User caller, String fileName, String mimeType, long sizeBytes) throws Exception {
        return mockMvc.perform(post("/api/v1/review/comment-attachments/initiate")
                .with(csrf())
                .header("Authorization", bearerFor(caller))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "workspaceId", s.workspace().getId(), "fileName", fileName, "mimeType", mimeType, "sizeBytes", sizeBytes))));
    }

    // OC D7 (OPEN_ITEMS N30 (b)): `sizeBytes` từng là `long` — thiếu trường ⇒ Jackson không bind được ⇒ 400 "không đọc được"
    // không nói trường nào. Là trường BẮT BUỘC nên phải là lỗi validation thường (400 kèm `data.sizeBytes`), cùng khuôn mọi
    // @NotBlank khác của body này. Guest DTO cùng hình dạng, cùng sửa.
    @Test
    void initiateAttachment_withoutSizeBytes_isAFieldValidationError() throws Exception {
        Scene s = scene();

        mockMvc.perform(post("/api/v1/review/comment-attachments/initiate")
                        .with(csrf())
                        .header("Authorization", bearerFor(s.admin()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "workspaceId", s.workspace().getId(), "fileName", "a.png", "mimeType", "image/png"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.sizeBytes").exists());
    }

    private static Map<String, Object> attachmentInput(String attachmentId, String fileName, String mimeType) {
        return Map.of("attachmentId", attachmentId, "fileName", fileName, "mimeType", mimeType, "width", 1920, "height", 1080);
    }

    /** Cùng công thức với {@code ReviewCommentServiceImpl.attachmentKey} cho tên đã an toàn. */
    private static String attachmentKey(Scene s, User user, String attachmentId, String safeFileName) {
        return "review-attach/" + s.workspace().getId() + "/" + user.getId() + "/" + attachmentId + "/" + safeFileName;
    }

    private static byte[] pngOf(int size) {
        byte[] bytes = new byte[size];
        System.arraycopy(PNG_HEAD, 0, bytes, 0, Math.min(PNG_HEAD.length, size));
        return bytes;
    }

    private ReviewVersion reload(ReviewVersion version) {
        return versionRepository.findById(version.getId()).orElseThrow();
    }

    private JsonNode parseData(String json) {
        return objectMapper.readTree(json).path("data");
    }

    private JsonNode dataOf(MvcResult result) throws Exception {
        return parseData(result.getResponse().getContentAsString());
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
