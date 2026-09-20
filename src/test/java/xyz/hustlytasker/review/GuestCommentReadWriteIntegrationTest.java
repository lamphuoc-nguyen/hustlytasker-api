package xyz.hustlytasker.review;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.review.entity.CommentAttachment;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.GuestSubscription;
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
import xyz.hustlytasker.review.repository.GuestSessionRepository;
import xyz.hustlytasker.review.repository.GuestSubscriptionRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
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
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * RV Giai đoạn E — phía khách trên {@code /r/}: đọc comment công khai (E1, {@code RV-17}), sửa/xoá/reaction/ảnh của mình
 * (E2), tải bản gốc (E3), xem ảnh (E4, cả nhân viên — {@code RV-23}), trạng thái nhận thư (E6).
 *
 * <p>Mỗi request khách mang một IP riêng qua {@code X-Forwarded-For}: mọi limiter của cụm khách key theo IP và cả file dùng
 * chung một Redis.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class GuestCommentReadWriteIntegrationTest {

    private static final String BASE = "/api/v1/review/share/";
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
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewCommentRepository commentRepository;
    @Autowired private CommentReactionRepository reactionRepository;
    @Autowired private CommentAttachmentRepository attachmentRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private GuestSessionRepository guestSessionRepository;
    @Autowired private GuestSubscriptionRepository subscriptionRepository;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private org.springframework.transaction.support.TransactionTemplate tx;

    @BeforeEach
    void resetFakes() {
        fakeR2Storage.reset();
    }

    // ================================================================================ E1

    @Test
    void aGuestSeesOnlyPublicCommentsOldestFirstWithMineAndReactedByMe() throws Exception {
        Scene s = scene();
        ReviewComment internalOne = staffComment(s, s.admin(), null);
        Guest me = guest(s.share());
        Guest other = guest(s.share());
        String mineId = dataOf(guestComment(s, me, Map.of("body", "của tôi")).andExpect(status().isCreated()).andReturn()).path("id").asString();
        String otherId = dataOf(guestComment(s, other, Map.of("body", "của người khác")).andExpect(status().isCreated()).andReturn()).path("id").asString();
        reactAsGuest(s, me, otherId, "👍").andExpect(status().isOk());

        MvcResult listed = mockMvc.perform(guestGet(s.share(), "/versions/" + s.version().getId() + "/comments")
                        .header("X-Guest-Token", me.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode data = dataOf(listed);
        assertEquals(2, data.size(), "comment nội bộ không bao giờ ra /r/");
        assertEquals(mineId, data.get(0).path("id").asString(), "cũ nhất trước");
        assertTrue(data.get(0).path("mine").asBoolean());
        assertEquals(false, data.get(1).path("mine").asBoolean());
        assertTrue(data.get(1).path("reactions").get(0).path("reactedByMe").asBoolean());
        for (JsonNode c : data) {
            assertEquals(false, c.path("internal").asBoolean());
            assertTrue(!internalOne.getId().equals(c.path("id").asString()));
        }

        // Không token: vẫn đọc được, nhưng không gì là "của tôi".
        JsonNode anonymous = dataOf(mockMvc.perform(guestGet(s.share(), "/versions/" + s.version().getId() + "/comments"))
                .andExpect(status().isOk()).andReturn());
        assertEquals(false, anonymous.get(0).path("mine").asBoolean());
        assertEquals(false, anonymous.get(1).path("reactions").get(0).path("reactedByMe").asBoolean());

        // Đọc vẫn được khi link tắt bình luận.
        ShareLink share = shareLinkRepository.findById(s.share().getId()).orElseThrow();
        share.setAllowComments(false);
        shareLinkRepository.save(share);
        mockMvc.perform(guestGet(s.share(), "/versions/" + s.version().getId() + "/comments")).andExpect(status().isOk());
    }

    /**
     * RV J1: kế hoạch E2 — mọi đường ghi của khách qua {@code allowComments}, trừ reaction/raw. Bản E chỉ kiểm ở tạo comment và
     * initiate ảnh; sửa/xoá lọt. Nhân viên tắt bình luận thì khách không sửa/xoá được nữa, nhưng vẫn đọc và thả reaction.
     */
    @Test
    void turningCommentsOffStopsGuestEditsAndDeletesButNotReadingOrReactions() throws Exception {
        Scene s = scene();
        Guest me = guest(s.share());
        String mineId = dataOf(guestComment(s, me, Map.of("body", "của tôi")).andExpect(status().isCreated()).andReturn())
                .path("id").asString();
        ShareLink share = shareLinkRepository.findById(s.share().getId()).orElseThrow();
        share.setAllowComments(false);
        shareLinkRepository.save(share);

        mockMvc.perform(guestJson(patch(BASE + s.share().getSlug() + "/comments/" + mineId), Map.of("body", "sửa khi đã tắt"))
                        .header("X-Guest-Token", me.token()))
                .andExpect(jsonPath("$.code").value(1167));
        mockMvc.perform(guestReq(delete(BASE + s.share().getSlug() + "/comments/" + mineId)).header("X-Guest-Token", me.token()))
                .andExpect(jsonPath("$.code").value(1167));
        reactAsGuest(s, me, mineId, "👍").andExpect(status().isOk());

        JsonNode listed = dataOf(mockMvc.perform(guestGet(s.share(), "/versions/" + s.version().getId() + "/comments"))
                .andExpect(status().isOk()).andReturn());
        assertEquals(1, listed.size(), "xoá bị chặn — comment còn nguyên");
        assertEquals("của tôi", listed.get(0).path("body").asString(), "sửa bị chặn — nội dung không đổi");
    }

    @Test
    void everyNewGuestRouteFailsClosedOnRevokedExpiredAndLockedLinksAndOnVersionsOutsideTheLink() throws Exception {
        Scene s = scene();
        Guest me = guest(s.share());
        String commentId = dataOf(guestComment(s, me, Map.of("body", "x")).andReturn()).path("id").asString();
        String versionId = s.version().getId();

        Map<String, Function<ShareLink, MockHttpServletRequestBuilder>> routes = new java.util.LinkedHashMap<>();
        routes.put("list", l -> guestGet(l, "/versions/" + versionId + "/comments"));
        routes.put("edit", l -> guestJson(patch(BASE + l.getSlug() + "/comments/" + commentId), Map.of("body", "y")).header("X-Guest-Token", me.token()));
        routes.put("delete", l -> guestReq(delete(BASE + l.getSlug() + "/comments/" + commentId)).header("X-Guest-Token", me.token()));
        routes.put("react", l -> guestJson(post(BASE + l.getSlug() + "/comments/" + commentId + "/reactions"), Map.of("emoji", "👍")).header("X-Guest-Token", me.token()));
        routes.put("initiate", l -> guestJson(post(BASE + l.getSlug() + "/comment-attachments/initiate"), Map.of("fileName", "a.png", "mimeType", "image/png", "sizeBytes", 10)).header("X-Guest-Token", me.token()));
        routes.put("raw", l -> guestGet(l, "/comment-attachments/" + UUID.randomUUID() + "/raw"));
        routes.put("download", l -> guestGet(l, "/versions/" + versionId + "/download-url"));
        routes.put("view", l -> guestGet(l, "/versions/" + versionId + "/view-url"));
        routes.put("notifications", l -> guestGet(l, "/notifications?assetId=" + s.asset().getId()).header("X-Guest-Token", me.token()));

        ShareLink revoked = shareLinkRepository.findById(s.share().getId()).orElseThrow();
        revoked.setRevokedAt(LocalDateTime.now());
        shareLinkRepository.save(revoked);
        for (var e : routes.entrySet()) {
            mockMvc.perform(e.getValue().apply(revoked)).andExpect(jsonPath("$.code").value(1159));
        }
        revoked.setRevokedAt(null);
        revoked.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        shareLinkRepository.save(revoked);
        for (var e : routes.entrySet()) {
            mockMvc.perform(e.getValue().apply(revoked)).andExpect(jsonPath("$.code").value(1160));
        }
        revoked.setExpiresAt(null);
        revoked.setPasswordHash(passwordEncoder.encode("secret123"));
        shareLinkRepository.save(revoked);
        for (var e : routes.entrySet()) {
            mockMvc.perform(e.getValue().apply(revoked)).andExpect(jsonPath("$.code").value(1161));
        }
        revoked.setPasswordHash(null);
        shareLinkRepository.save(revoked);

        // Version của workspace khác, và bản cũ khi showAllVersions=false ⇒ cùng 1164.
        Scene foreign = scene();
        mockMvc.perform(guestGet(s.share(), "/versions/" + foreign.version().getId() + "/comments"))
                .andExpect(jsonPath("$.code").value(1164));
        ReviewVersion v2 = newVersion(s, ReviewMediaKind.VIDEO, "v2.mp4", "video/mp4", 2, true);
        mockMvc.perform(guestGet(s.share(), "/versions/" + s.version().getId() + "/comments"))
                .andExpect(jsonPath("$.code").value(1164));
        mockMvc.perform(guestGet(s.share(), "/versions/" + v2.getId() + "/comments")).andExpect(status().isOk());
    }

    // ================================================================================ E2

    @Test
    void aGuestEditsAndDeletesOnlyTheirOwnCommentsAndTheCounterFollows() throws Exception {
        Scene s = scene();
        Guest me = guest(s.share());
        Guest other = guest(s.share());
        String mineId = dataOf(guestComment(s, me, Map.of("body", "bản đầu")).andReturn()).path("id").asString();
        // Reply công khai của nhân viên dưới comment của khách — kế thừa internal=false.
        mockMvc.perform(post("/api/v1/review/versions/" + s.version().getId() + "/comments")
                        .with(csrf()).header("Authorization", bearerFor(s.admin()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "đã ghi nhận", "parentId", mineId))))
                .andExpect(status().isCreated());
        assertEquals(2, reload(s.version()).getCommentCount());

        mockMvc.perform(guestJson(patch(BASE + s.share().getSlug() + "/comments/" + mineId), Map.of("body", "sửa lén"))
                        .header("X-Guest-Token", other.token()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1304));
        mockMvc.perform(guestJson(patch(BASE + s.share().getSlug() + "/comments/" + mineId), Map.of("body", "không token")))
                .andExpect(jsonPath("$.code").value(1163));
        mockMvc.perform(guestJson(patch(BASE + s.share().getSlug() + "/comments/" + mineId), Map.of("body", " bản hai "))
                        .header("X-Guest-Token", me.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.body").value("bản hai"))
                .andExpect(jsonPath("$.data.mine").value(true))
                .andExpect(jsonPath("$.data.editedAt").isNotEmpty());

        // Comment nội bộ: khách không sửa được và không được biết nó tồn tại.
        ReviewComment internal = staffComment(s, s.admin(), null);
        mockMvc.perform(guestJson(patch(BASE + s.share().getSlug() + "/comments/" + internal.getId()), Map.of("body", "?"))
                        .header("X-Guest-Token", me.token()))
                .andExpect(jsonPath("$.code").value(1164));

        mockMvc.perform(guestReq(delete(BASE + s.share().getSlug() + "/comments/" + mineId)).header("X-Guest-Token", other.token()))
                .andExpect(jsonPath("$.code").value(1304));
        mockMvc.perform(guestReq(delete(BASE + s.share().getSlug() + "/comments/" + mineId)).header("X-Guest-Token", me.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.removed").value(2));
        assertNotNull(commentRepository.findById(mineId).orElseThrow().getDeletedAt());
        // 2 (khách + reply nhân viên) - 2 = 0; comment nội bộ tạo qua repo không đụng bộ đếm.
        assertEquals(0, reload(s.version()).getCommentCount());
    }

    @Test
    void anyGuestOnTheLinkResolvesAndReopensClientThreadsButNeverTheTeamsOrAReply() throws Exception {
        Scene s = scene();
        Guest author = guest(s.share());
        Guest colleague = guest(s.share());
        String threadId = dataOf(guestComment(s, author, Map.of("body", "cắt gọn đoạn mở")).andReturn()).path("id").asString();
        String replyId = dataOf(guestComment(s, author, Map.of("body", "thêm", "parentId", threadId)).andReturn()).path("id").asString();
        String resolvePath = BASE + s.share().getSlug() + "/comments/" + threadId + "/resolve";

        mockMvc.perform(guestReq(post(resolvePath)).header("X-Guest-Token", colleague.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resolvedAt").isNotEmpty())
                .andExpect(jsonPath("$.data.resolvedById").doesNotExist());
        mockMvc.perform(guestReq(delete(resolvePath)).header("X-Guest-Token", author.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resolvedAt").doesNotExist());
        mockMvc.perform(guestReq(post(resolvePath))).andExpect(jsonPath("$.code").value(1163));
        mockMvc.perform(guestReq(post(BASE + s.share().getSlug() + "/comments/" + replyId + "/resolve"))
                        .header("X-Guest-Token", author.token()))
                .andExpect(status().is4xxClientError());

        // A public team thread is the team's to close.
        ReviewComment team = commentRepository.save(ReviewComment.builder()
                .versionId(s.version().getId()).body("đã sửa caption").authorId(s.admin().getId()).internal(false).build());
        mockMvc.perform(guestReq(post(BASE + s.share().getSlug() + "/comments/" + team.getId() + "/resolve"))
                        .header("X-Guest-Token", author.token()))
                .andExpect(jsonPath("$.code").value(1304));
        assertNull(commentRepository.findById(team.getId()).orElseThrow().getResolvedAt());
    }

    @Test
    void guestReactionsCountOncePerSessionAndNeedAnExistingSession() throws Exception {
        Scene s = scene();
        Guest me = guest(s.share());
        Guest other = guest(s.share());
        String commentId = dataOf(guestComment(s, other, Map.of("body", "x")).andReturn()).path("id").asString();
        String url = BASE + s.share().getSlug() + "/comments/" + commentId + "/reactions";

        mockMvc.perform(guestJson(post(url), Map.of("emoji", "❤️")))
                .andExpect(jsonPath("$.code").value(1163));
        reactAsGuest(s, me, commentId, "❤️").andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].count").value(1))
                .andExpect(jsonPath("$.data[0].reactedByMe").value(true));
        reactAsGuest(s, me, commentId, "❤️").andExpect(status().isOk()).andExpect(jsonPath("$.data[0].count").value(1));
        reactAsGuest(s, other, commentId, "❤️").andExpect(status().isOk()).andExpect(jsonPath("$.data[0].count").value(2));
        reactAsGuest(s, me, commentId, "nope").andExpect(jsonPath("$.code").value(1303));
        assertTrue(reactionRepository.findByCommentId(commentId).stream()
                .allMatch(r -> r.getReactorKey().startsWith("g:") && r.getGuestSessionId() != null && r.getUserId() == null));

        mockMvc.perform(guestReq(delete(url + "/❤️")).header("X-Guest-Token", me.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].count").value(1))
                .andExpect(jsonPath("$.data[0].reactedByMe").value(false));

        // Reaction lên comment nội bộ ⇒ 1164.
        ReviewComment internal = staffComment(s, s.admin(), null);
        reactAsGuest(s, me, internal.getId(), "👍").andExpect(jsonPath("$.code").value(1164));
    }

    @Test
    void aGuestAttachesAnImageTheyUploadedAndCannotReadAnInternalAttachment() throws Exception {
        Scene s = scene();
        Guest me = guest(s.share());
        Guest other = guest(s.share());

        mockMvc.perform(guestJson(post(BASE + s.share().getSlug() + "/comment-attachments/initiate"),
                        Map.of("fileName", "shot.png", "mimeType", "image/png", "sizeBytes", 10)))
                .andExpect(jsonPath("$.code").value(1163));
        JsonNode ticket = dataOf(mockMvc.perform(guestJson(post(BASE + s.share().getSlug() + "/comment-attachments/initiate"),
                        Map.of("fileName", "shot.png", "mimeType", "image/png", "sizeBytes", 10))
                        .header("X-Guest-Token", me.token()))
                .andExpect(status().isCreated())
                .andReturn());
        String attachmentId = ticket.path("attachmentId").asString();
        String key = "review-attach/" + s.workspace().getId() + "/guest-" + me.sessionId() + "/" + attachmentId + "/shot.png";
        fakeR2Storage.putForTest(key, pngOf(512), "image/png");

        Map<String, Object> attachment = Map.of("attachmentId", attachmentId, "fileName", "shot.png", "mimeType", "image/png");
        // Phiên khác không gắn được ảnh của tôi: key dựng từ phiên của họ ⇒ không có object.
        guestComment(s, other, Map.of("body", "cướp ảnh", "attachments", List.of(attachment)))
                .andExpect(jsonPath("$.code").value(1297));
        String commentId = dataOf(guestComment(s, me, Map.of("attachments", List.of(attachment)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.body").value(""))
                .andExpect(jsonPath("$.data.attachments[0].url")
                        .value(BASE + s.share().getSlug() + "/comment-attachments/" + attachmentId + "/raw"))
                .andReturn()).path("id").asString();
        assertEquals(commentId, attachmentRepository.findById(attachmentId).orElseThrow().getCommentId());

        // AF A1.4: từ khi gắn, ảnh được phục vụ từ key cuối (…/final/…), không còn ở key mà vé PUT trỏ vào.
        String servedKey = attachmentRepository.findById(attachmentId).orElseThrow().getR2Key();
        assertNotEquals(key, servedKey);
        mockMvc.perform(guestGet(s.share(), "/comment-attachments/" + attachmentId + "/raw"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString(servedKey)));

        // Ảnh của comment nội bộ: 1164, như không tồn tại.
        ReviewComment internal = staffComment(s, s.admin(), null);
        CommentAttachment internalImage = attachmentRepository.save(CommentAttachment.builder()
                .id(UUID.randomUUID().toString()).commentId(internal.getId())
                .r2Key("review-attach/" + s.workspace().getId() + "/" + s.admin().getId() + "/x/secret.png")
                .fileName("secret.png").mimeType("image/png").sizeBytes(10L).createdAt(LocalDateTime.now()).build());
        mockMvc.perform(guestGet(s.share(), "/comment-attachments/" + internalImage.getId() + "/raw"))
                .andExpect(jsonPath("$.code").value(1164));
    }

    /**
     * AF C1 (3), N45 (1) — presigner không ký {@code Content-Type} lúc PUT, nên R2 lưu kiểu client tự đặt: một file mở đầu bằng
     * magic PNG (qua sniff) mà PUT kèm {@code text/html} vẫn chạy như trang HTML trên domain R2. Chốt thật nằm lúc PHỤC VỤ: mọi
     * URL xem ảnh (nhân viên, ảnh đính kèm của nhân viên và khách) ép {@code response-content-type} = mime chuẩn hoá đã lưu;
     * mime ngoài allowlist (hàng cũ trước bản vá) ⇒ {@code application/octet-stream}, không bao giờ để trình duyệt tự hiểu.
     */
    @Test
    void everyImageViewUrlForcesTheServedContentType() throws Exception {
        Scene s = scene();
        // Ảnh đính kèm trước: comment của khách gắn vào v1 (video head) — tạo version ảnh head trước thì v1 rời link.
        Guest me = guest(s.share());
        String commentId = dataOf(guestComment(s, me, Map.of("body", "ảnh"))
                .andExpect(status().isCreated()).andReturn()).path("id").asString();
        CommentAttachment image = attachmentRepository.save(CommentAttachment.builder()
                .id(UUID.randomUUID().toString()).commentId(commentId)
                .r2Key("review-attach/" + s.workspace().getId() + "/guest-" + me.sessionId() + "/x/final/shot.png")
                .fileName("shot.png").mimeType("image/png").sizeBytes(10L).createdAt(LocalDateTime.now()).build());
        mockMvc.perform(guestGet(s.share(), "/comment-attachments/" + image.getId() + "/raw"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("response-content-type=image%2Fpng")));
        mockMvc.perform(get("/api/v1/review/comment-attachments/" + image.getId() + "/raw").header("Authorization", bearerFor(s.admin())))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("response-content-type=image%2Fpng")));

        ReviewVersion png = newVersion(s, ReviewMediaKind.IMAGE, "still.png", "image/png", 2, true);
        mockMvc.perform(get("/api/v1/review/versions/" + png.getId() + "/view-url").header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString("response-content-type=image%2Fpng")));

        ReviewVersion legacySvg = newVersion(s, ReviewMediaKind.IMAGE, "old.svg", "image/svg+xml", 3, true);
        mockMvc.perform(get("/api/v1/review/versions/" + legacySvg.getId() + "/view-url").header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url")
                        .value(org.hamcrest.Matchers.containsString("response-content-type=application%2Foctet-stream")));
    }

    // ================================================================================ E3/E4

    @Test
    void downloadUrlHonoursBothShareFlagsAndTheReviewState() throws Exception {
        Scene s = scene();
        String path = "/versions/" + s.version().getId() + "/download-url";

        mockMvc.perform(guestGet(s.share(), path)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1305));

        ShareLink share = shareLinkRepository.findById(s.share().getId()).orElseThrow();
        share.setAllowDownload(true);
        shareLinkRepository.save(share);
        mockMvc.perform(guestGet(s.share(), path)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1306));

        ReviewVersion approved = reload(s.version());
        approved.setReviewState(ReviewState.APPROVED);
        versionRepository.save(approved);
        mockMvc.perform(guestGet(s.share(), path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fileName").value("v1.mp4"))
                .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString(s.version().getR2Key())))
                .andExpect(jsonPath("$.data.expiresAt").isNotEmpty());

        share.setDownloadOnlyWhenApproved(false);
        shareLinkRepository.save(share);
        approved.setReviewState(ReviewState.AWAITING_REVIEW);
        versionRepository.save(approved);
        mockMvc.perform(guestGet(s.share(), path)).andExpect(status().isOk());
    }

    @Test
    void viewUrlServesImagesToGuestsAndStaffButNeverVideos() throws Exception {
        Scene s = scene();
        ReviewVersion image = newVersion(s, ReviewMediaKind.IMAGE, "still.png", "image/png", 2, true);
        // AF C3 (N45 (2)) — viết lại có lý do: bản cũ của test này ghim khách nhận BẢN GỐC trên link TẮT tải (scene() đặt
        // allowDownload=false) — đúng lỗ N45 (2). Nay bản gốc chỉ khi khách tải được đúng bản đó (D-AF-10), nên link ở đây bật
        // tải và không đòi duyệt; nhánh tắt tải ⇒ preview/1341/1342 được ghim ở nhóm test AF C3 bên dưới.
        ShareLink downloadable = shareLinkRepository.findById(s.share().getId()).orElseThrow();
        downloadable.setAllowDownload(true);
        downloadable.setDownloadOnlyWhenApproved(false);
        shareLinkRepository.save(downloadable);

        mockMvc.perform(guestGet(s.share(), "/versions/" + image.getId() + "/view-url"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mimeType").value("image/png"))
                .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString(image.getR2Key())));
        mockMvc.perform(get("/api/v1/review/versions/" + image.getId() + "/view-url").header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString(image.getR2Key())));
        mockMvc.perform(get("/api/v1/review/versions/" + image.getId() + "/view-url").header("Authorization", bearerFor(newUser("stranger"))))
                .andExpect(jsonPath("$.code").value(1144));

        // Video: head giờ là ảnh, nên bản video cũ chỉ tới được khi link bật showAllVersions.
        ShareLink share = shareLinkRepository.findById(s.share().getId()).orElseThrow();
        share.setShowAllVersions(true);
        shareLinkRepository.save(share);
        mockMvc.perform(guestGet(s.share(), "/versions/" + s.version().getId() + "/view-url"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1307));
        mockMvc.perform(get("/api/v1/review/versions/" + s.version().getId() + "/view-url").header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1307));
    }

    // ================================================================================ AF C3 (N45 (2))

    /**
     * N45 (2) — trước bản vá {@code issueGuestViewUrl} không đọc {@code allowDownload}: link TẮT tải vẫn đưa khách presign bản
     * GỐC, "chặn tải" với ảnh chỉ là UI. Chốt 2026-09-12: khách chỉ nhận bản preview; chưa có preview ⇒ 1341 và KHÔNG BAO GIỜ
     * rơi về bản gốc. Nhân viên vẫn xem gốc.
     */
    @Test
    void aGuestOnADownloadDisabledLinkNeverReceivesTheOriginalImage() throws Exception {
        Scene s = scene();
        ReviewVersion image = newVersion(s, ReviewMediaKind.IMAGE, "still.png", "image/png", 2, true);

        mockMvc.perform(guestGet(s.share(), "/versions/" + image.getId() + "/view-url"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1341))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(image.getR2Key()))));
        mockMvc.perform(get("/api/v1/review/versions/" + image.getId() + "/view-url").header("Authorization", bearerFor(s.editor())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString(image.getR2Key())));
    }

    /**
     * D-AF-10 — bản gốc chỉ khi khách TẢI được đúng bản đó, cùng điều kiện {@code issueGuestDownloadUrl}: link bật tải nhưng
     * "chỉ tải khi đã duyệt" (mặc định {@code true}) mà bản CHƯA duyệt thì xem bản gốc chính là tải trước khi duyệt — đúng lỗ hệ
     * cũ ghi ở {@code image-preview.ts:3} (cả hai cờ).
     */
    @Test
    void theGuestSeesTheOriginalOnlyWhenTheSameGuestCouldDownloadIt() throws Exception {
        Scene s = scene();
        ReviewVersion image = newVersion(s, ReviewMediaKind.IMAGE, "still.png", "image/png", 2, true);
        ShareLink share = shareLinkRepository.findById(s.share().getId()).orElseThrow();
        share.setAllowDownload(true);
        shareLinkRepository.save(share);
        String path = "/versions/" + image.getId() + "/view-url";

        mockMvc.perform(guestGet(s.share(), path))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1341));

        ReviewVersion approved = reload(image);
        approved.setReviewState(ReviewState.APPROVED);
        versionRepository.save(approved);
        mockMvc.perform(guestGet(s.share(), path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString(image.getR2Key())));

        approved = reload(image);
        approved.setReviewState(ReviewState.AWAITING_REVIEW);
        versionRepository.save(approved);
        share = shareLinkRepository.findById(s.share().getId()).orElseThrow();
        share.setDownloadOnlyWhenApproved(false);
        shareLinkRepository.save(share);
        mockMvc.perform(guestGet(s.share(), path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString(image.getR2Key())));
    }

    /** AF C3 — có preview ⇒ khách tắt tải nhận đúng object preview, kiểu phục vụ {@code image/webp}, không một ký tự nào của r2Key. */
    @Test
    void aGuestOnADownloadDisabledLinkIsServedThePreviewAsWebp() throws Exception {
        Scene s = scene();
        ReviewVersion image = newVersion(s, ReviewMediaKind.IMAGE, "still.png", "image/png", 2, true);
        String previewKey = "reviews/" + s.workspace().getId() + "/previews/" + image.getId() + ".webp";
        fakeR2Storage.putForTest(previewKey, "webp", "image/webp");
        ReviewVersion withPreview = reload(image);
        withPreview.setPreviewKey(previewKey);
        versionRepository.save(withPreview);

        mockMvc.perform(guestGet(s.share(), "/versions/" + image.getId() + "/view-url"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mimeType").value("image/webp"))
                .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString(previewKey)))
                .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString("response-content-type=image%2Fwebp")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(image.getR2Key()))));
    }

    /** AF C3 — ảnh vượt trần/hỏng (Q-AF-4: khách thấy báo lỗi) ⇒ 1342, vẫn không rơi về bản gốc. */
    @Test
    void aPreviewThatCannotBeMadeTellsTheGuestInsteadOfFallingBackToTheOriginal() throws Exception {
        Scene s = scene();
        ReviewVersion image = newVersion(s, ReviewMediaKind.IMAGE, "huge.tif", "image/tiff", 2, true);
        ReviewVersion failed = reload(image);
        failed.setPreviewFailedAt(LocalDateTime.now());
        versionRepository.save(failed);

        mockMvc.perform(guestGet(s.share(), "/versions/" + image.getId() + "/view-url"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1342))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(image.getR2Key()))));
    }

    // ================================================================================ E6

    @Test
    void notificationStatusReflectsOnlyVerifiedAndActiveSubscriptions() throws Exception {
        Scene s = scene();
        Guest me = guest(s.share());
        String path = "/notifications?assetId=" + s.asset().getId();

        mockMvc.perform(guestGet(s.share(), path)).andExpect(jsonPath("$.code").value(1163));
        mockMvc.perform(guestGet(s.share(), path).header("X-Guest-Token", me.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.subscribed").value(false))
                .andExpect(jsonPath("$.data.email").value(me.email()));

        // Dòng chờ PIN đi đúng đường của F08 D1 (native INSERT) — save() với id gán tay đi đường merge và ném stale.
        tx.executeWithoutResult(status -> subscriptionRepository.insertPendingIfAbsent(UUID.randomUUID().toString(), me.email(),
                s.asset().getId(), s.share().getId(), me.sessionId(), UUID.randomUUID().toString(), LocalDateTime.now()));
        mockMvc.perform(guestGet(s.share(), path).header("X-Guest-Token", me.token()))
                .andExpect(jsonPath("$.data.subscribed").value(false));
        tx.executeWithoutResult(status -> subscriptionRepository.markVerified(me.email(), s.share().getId(), "203.0.113.9", LocalDateTime.now()));
        mockMvc.perform(guestGet(s.share(), path).header("X-Guest-Token", me.token()))
                .andExpect(jsonPath("$.data.subscribed").value(true));
        GuestSubscription sub = subscriptionRepository.findByEmailAndAssetId(me.email(), s.asset().getId()).orElseThrow();
        sub.setUnsubscribedAt(LocalDateTime.now());
        subscriptionRepository.save(sub);
        mockMvc.perform(guestGet(s.share(), path).header("X-Guest-Token", me.token()))
                .andExpect(jsonPath("$.data.subscribed").value(false));

        // Asset ngoài link ⇒ 1164, không lộ gì.
        Scene foreign = scene();
        mockMvc.perform(guestGet(s.share(), "/notifications?assetId=" + foreign.asset().getId()).header("X-Guest-Token", me.token()))
                .andExpect(jsonPath("$.code").value(1164));
    }

    // ================================================================================ fixtures

    private record Scene(Workspace workspace, User admin, User editor, ReviewAsset asset, ReviewVersion version, ShareLink share) {
    }

    private record Guest(String token, String sessionId, String email) {
    }

    /** Workspace + admin + editor + task + asset + v1 video READY (60s, có r2Key) + link mở, cho bình luận, chỉ chứa asset đó. */
    private Scene scene() {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        Task task = taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID()).status(TaskStatusCatalog.REVIEW_A5)
                .workspaceId(workspace.getId()).assigneeId(editor.getId()).value(BigDecimal.ZERO).build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder()
                .workspaceId(workspace.getId()).name("root").path("/").depth(0)
                .systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(workspace.getId()).taskId(task.getId())
                .name("asset_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO).createdById(editor.getId()).build());
        ShareLink share = shareLinkRepository.save(ShareLink.builder()
                .slug("s-" + UUID.randomUUID()).workspaceId(workspace.getId()).createdById(admin.getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true).showAllVersions(false).build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), share.getId(), asset.getId());
        Scene partial = new Scene(workspace, admin, editor, asset, null, share);
        ReviewVersion version = newVersion(partial, ReviewMediaKind.VIDEO, "v1.mp4", "video/mp4", 1, true);
        return new Scene(workspace, admin, editor, assetRepository.findById(asset.getId()).orElseThrow(), version, share);
    }

    private ReviewVersion newVersion(Scene s, ReviewMediaKind kind, String fileName, String mime, int number, boolean head) {
        ReviewVersion version = versionRepository.save(ReviewVersion.builder()
                .assetId(s.asset().getId()).versionNumber(number).workspaceId(s.workspace().getId())
                .fileName(fileName).mediaKind(kind).mimeType(mime).sizeBytes(1024L)
                .durationMs(kind == ReviewMediaKind.VIDEO ? 60_000 : null)
                .r2Key("review/" + s.workspace().getId() + "/" + s.asset().getId() + "/" + UUID.randomUUID() + "/" + fileName)
                .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(s.editor().getId()).build());
        if (head) {
            ReviewAsset fresh = assetRepository.findById(s.asset().getId()).orElseThrow();
            fresh.setCurrentVersionId(version.getId());
            assetRepository.save(fresh);
        }
        return version;
    }

    /** Một phiên khách mới qua POST /identity — token thô chỉ được thấy ở đây. */
    private Guest guest(ShareLink share) throws Exception {
        String email = "khach-" + UUID.randomUUID() + "@example.com";
        JsonNode data = dataOf(mockMvc.perform(guestJson(post(BASE + share.getSlug() + "/identity"), Map.of("name", "Khách", "email", email)))
                .andExpect(status().isCreated()).andReturn());
        GuestSession session = guestSessionRepository.findAll().stream()
                .filter(g -> share.getId().equals(g.getShareLinkId()) && email.equals(g.getEmail()))
                .findFirst().orElseThrow();
        return new Guest(data.path("guestToken").asString(), session.getId(), email);
    }

    private ReviewComment staffComment(Scene s, User author, String parentId) {
        return commentRepository.save(ReviewComment.builder()
                .versionId(s.version().getId()).body("nội bộ " + UUID.randomUUID())
                .authorId(author.getId()).internal(true).parentId(parentId).build());
    }

    private ResultActions guestComment(Scene s, Guest guest, Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("versionId", s.version().getId());
        return mockMvc.perform(guestJson(post(BASE + s.share().getSlug() + "/comments"), body).header("X-Guest-Token", guest.token()));
    }

    private ResultActions reactAsGuest(Scene s, Guest guest, String commentId, String emoji) throws Exception {
        return mockMvc.perform(guestJson(post(BASE + s.share().getSlug() + "/comments/" + commentId + "/reactions"), Map.of("emoji", emoji))
                .header("X-Guest-Token", guest.token()));
    }

    private MockHttpServletRequestBuilder guestGet(ShareLink share, String pathAfterSlug) {
        return guestReq(get(BASE + share.getSlug() + pathAfterSlug));
    }

    /** Jackson 3 ném unchecked nên dùng được trong lambda của bảng route. */
    private MockHttpServletRequestBuilder guestJson(MockHttpServletRequestBuilder builder, Map<String, Object> body) {
        return guestReq(builder).contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
    }

    private static MockHttpServletRequestBuilder guestReq(MockHttpServletRequestBuilder builder) {
        return builder.with(csrf()).header("X-Forwarded-For", "203.0.113." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1));
    }

    private static byte[] pngOf(int size) {
        byte[] bytes = new byte[size];
        System.arraycopy(PNG_HEAD, 0, bytes, 0, Math.min(PNG_HEAD.length, size));
        return bytes;
    }

    private ReviewVersion reload(ReviewVersion version) {
        return versionRepository.findById(version.getId()).orElseThrow();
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
