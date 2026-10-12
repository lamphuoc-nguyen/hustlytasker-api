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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.entity.GuestSubscription;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.entity.ShareLinkItem;
import xyz.hustlytasker.review.repository.GuestSubscriptionRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.util.ReviewFolderPathResolver;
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

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * RV Giai đoạn H3–H5 — asset và chồng version phía nhân viên. H3: đổi tên asset, danh sách version, URL tải một version.
 *
 * <p>Dữ liệu dựng thẳng qua repository (đặt được version đang upload / trong thùng rác mà không cần chạy cả pipeline); mọi
 * khẳng định đi qua HTTP thật.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewAssetVersionIntegrationTest {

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
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private GuestSubscriptionRepository guestSubscriptionRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ReviewFolderPathResolver folderPathResolver;

    // ================================================================================ H3 · đổi tên

    @Test
    void renamingRejectsSiblingClashesStaleRowVersionsAndBadNamesButAllowsACaseChangeOfItself() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "a.mp4", ReviewMediaKind.VIDEO);
        asset(s, "b.mp4", ReviewMediaKind.VIDEO);
        int rowVersion = assetRepository.findById(a.getId()).orElseThrow().getRowVersion();

        rename(s.staff(), a.getId(), "B.MP4", null).andExpect(status().isConflict()).andExpect(code(1316));
        rename(s.staff(), a.getId(), "x/y.mp4", null).andExpect(code(1315));
        rename(s.staff(), a.getId(), "c.mp4", rowVersion + 5).andExpect(code(1317));

        JsonNode renamed = dataOf(rename(s.staff(), a.getId(), "A.mp4", rowVersion).andExpect(status().isOk()));
        assertEquals("A.mp4", renamed.path("name").asString(), "đổi hoa thường của chính tên mình không phải va tên");
        assertEquals(rowVersion + 1, renamed.path("rowVersion").asInt());

        JsonNode unchanged = dataOf(rename(s.staff(), a.getId(), "  A.mp4 ", null).andExpect(status().isOk()));
        assertEquals(rowVersion + 1, unchanged.path("rowVersion").asInt(), "tên y hệt sau trim ⇒ không ghi, không bump");

        rename(scene().staff(), a.getId(), "stolen.mp4", null).andExpect(status().isNotFound()).andExpect(code(1314));
    }

    // ================================================================================ H3 · danh sách version

    @Test
    void theVersionListShowsEveryLiveVersionNewestFirstAndMarksTheHead() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "cut.mp4", ReviewMediaKind.VIDEO);
        version(s, a, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion v2 = version(s, a, 2, ReviewPipelineStatus.READY, null);
        version(s, a, 3, ReviewPipelineStatus.UPLOADING, null);
        version(s, a, 4, ReviewPipelineStatus.READY, LocalDateTime.now());
        assetRepository.setCurrentVersion(a.getId(), v2.getId());

        JsonNode data = dataOf(perform(get("/api/v1/review/assets/" + a.getId() + "/versions"), s.staff())
                .andExpect(status().isOk()));

        List<Integer> numbers = new ArrayList<>();
        data.path("versions").forEach(v -> numbers.add(v.path("versionNumber").asInt()));
        assertEquals(List.of(3, 2, 1), numbers, "mọi version sống (kể cả đang upload), số lớn trước; bản trong thùng rác vắng");
        assertFalse(data.path("versions").get(0).path("current").asBoolean());
        assertTrue(data.path("versions").get(1).path("current").asBoolean());
        assertEquals(v2.getId(), data.path("asset").path("currentVersionId").asString());
        assertEquals(3, data.path("asset").path("versionCount").asInt());

        perform(get("/api/v1/review/assets/" + a.getId() + "/versions"), scene().staff()).andExpect(code(1314));
    }

    // ================================================================================ H3 · tải một version

    @Test
    void aVersionDownloadUrlKeepsTheVietnameseFileNameAndExistsOnlyForALiveReadyVersion() throws Exception {
        Scene s = scene();
        String fileName = "Bản cuối.png";
        ReviewAsset a = asset(s, fileName, ReviewMediaKind.IMAGE);
        ReviewVersion ready = version(s, a, 1, ReviewPipelineStatus.READY, null);

        JsonNode data = dataOf(perform(get("/api/v1/review/versions/" + ready.getId() + "/download-url"), s.staff())
                .andExpect(status().isOk()));
        String url = URLDecoder.decode(data.path("url").asString(), StandardCharsets.UTF_8);
        assertTrue(url.contains("ttlSeconds=900"), url);
        assertTrue(url.contains("response-content-disposition=attachment; filename=\"Ban cuoi.png\"; "
                + "filename*=UTF-8''B%E1%BA%A3n%20cu%E1%BB%91i.png"), url);
        assertEquals(fileName, data.path("fileName").asString());

        ReviewVersion uploading = version(s, a, 2, ReviewPipelineStatus.UPLOADING, null);
        perform(get("/api/v1/review/versions/" + uploading.getId() + "/download-url"), s.staff())
                .andExpect(code(ErrorCode.REVIEW_VERSION_NOT_READY.getCode()));
        ReviewVersion trashed = version(s, a, 3, ReviewPipelineStatus.READY, LocalDateTime.now());
        perform(get("/api/v1/review/versions/" + trashed.getId() + "/download-url"), s.staff()).andExpect(code(1314));
        perform(get("/api/v1/review/versions/" + ready.getId() + "/download-url"), scene().staff()).andExpect(code(1314));

        ReviewAsset trashedAsset = asset(s, "gone.png", ReviewMediaKind.IMAGE);
        ReviewVersion inTrashedAsset = version(s, trashedAsset, 1, ReviewPipelineStatus.READY, null);
        ReviewAsset toTrash = assetRepository.findById(trashedAsset.getId()).orElseThrow();
        toTrash.setDeletedAt(LocalDateTime.now());
        assetRepository.saveAndFlush(toTrash);
        perform(get("/api/v1/review/versions/" + inTrashedAsset.getId() + "/download-url"), s.staff()).andExpect(code(1314));
    }

    // ================================================================================ H4 · version trong thùng rác

    /**
     * Xoá head ⇒ head lùi về bản READY số lớn nhất còn sống ngay trong transaction (trang khách đọc head — không có khoảnh
     * khắc asset trống), không bridge. Khôi phục nó ⇒ head tiến lại ⇒ bridge Q-RV-20. Counter thư mục trừ rồi cộng lại byte.
     */
    @Test
    void trashingTheHeadMovesItBackAndRestoringItMovesItForwardWithTheBridge() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "cut.mp4", ReviewMediaKind.VIDEO);
        ReviewVersion v1 = version(s, a, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion v2 = version(s, a, 2, ReviewPipelineStatus.READY, null);
        assetRepository.setCurrentVersion(a.getId(), v2.getId());
        ReviewFolder before = rootOf(s);

        JsonNode deleted = dataOf(trashItems(s.staff(), s, "VERSION", v2.getId()).andExpect(status().isOk()));
        assertEquals(1, deleted.path("versions").asInt());
        assertEquals(0, deleted.path("assets").asInt());
        ReviewAsset afterDelete = assetRepository.findById(a.getId()).orElseThrow();
        assertEquals(v1.getId(), afterDelete.getCurrentVersionId(), "head lùi về bản READY số lớn nhất còn sống");
        assertEquals(null, afterDelete.getDeletedAt(), "asset vẫn sống");
        assertEquals(before.getTotalSizeBytes() - 100, rootOf(s).getTotalSizeBytes());
        assertEquals(before.getItemCount(), rootOf(s).getItemCount(), "xoá lẻ version không bớt mục");
        assertEquals(0, readyPublicationsFor(v1.getId()), "head lùi không bridge");

        JsonNode trash = dataOf(perform(get("/api/v1/review/trash?workspaceId=" + s.workspace().getId()), s.staff())
                .andExpect(status().isOk()));
        JsonNode row = trash.path("items").get(0);
        assertEquals("VERSION", row.path("type").asString());
        assertEquals(v2.getId(), row.path("id").asString());
        assertEquals(a.getId(), row.path("assetId").asString());
        assertEquals(2, row.path("versionNumber").asInt());

        restoreItems(s.staff(), s, "VERSION", v2.getId()).andExpect(status().isOk());
        assertEquals(v2.getId(), assetRepository.findById(a.getId()).orElseThrow().getCurrentVersionId());
        assertEquals(before.getTotalSizeBytes(), rootOf(s).getTotalSizeBytes(), "khôi phục cộng lại byte (N31)");
        assertEquals(1, readyPublicationsFor(v2.getId()), "head tiến lên bản khách chưa thấy ⇒ bridge Q-RV-20");
    }

    /**
     * Spec v2 R5 / V7 (W3 fix): binning the head the client was sent while the task is with them is V7 like any new head
     * — the older cut now head may never have been sent (a v2 rejected internally before v3 went out), and the client
     * could approve it (V8). Their link dies in the same transaction; the bridge (V7 only) takes the task back to internal
     * review and clears the "awaiting client" mark. Before, "head only moves back" bridged nothing.
     */
    @Test
    void trashingTheHeadTheClientWasSentRevokesTheirLinkAndTakesTheTaskBack() throws Exception {
        Scene s = scene();
        Task task = sentTask(s);
        ReviewAsset a = taskAsset(s, task, "cut.mp4");
        ReviewVersion v1 = version(s, a, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion v2 = version(s, a, 2, ReviewPipelineStatus.READY, null);
        assetRepository.setCurrentVersion(a.getId(), v2.getId());
        ShareLink clientLink = clientLink(s, task, a);

        trashItems(s.staff(), s, "VERSION", v2.getId()).andExpect(status().isOk());

        assertEquals(v1.getId(), assetRepository.findById(a.getId()).orElseThrow().getCurrentVersionId());
        assertTrue(shareLinkRepository.findById(clientLink.getId()).orElseThrow().getRevokedAt() != null,
                "R5: the client's link never shows a cut nobody re-sent");
        assertEquals(1, readyPublicationsFor(v1.getId()), "the V7 bridge");
        awaitUntil("V7 takes the task back to internal review",
                () -> TaskStatusCatalog.REVIEW_A2.equals(taskRepository.findById(task.getId()).orElseThrow().getStatus()));
        assertNull(taskRepository.findById(task.getId()).orElseThrow().getClientReview(), "the awaiting mark is cleared");
    }

    /** Convention H-2 still holds where the client is not involved: a task in internal review keeps its links. */
    @Test
    void detachingTheHeadOfATaskInInternalReviewRevokesNothing() throws Exception {
        Scene s = scene();
        Task task = newTask(s);
        jdbcTemplate.update("UPDATE \"Task\" SET status = ? WHERE id = ?", TaskStatusCatalog.REVIEW_A2, task.getId());
        ReviewAsset a = taskAsset(s, task, "cut.mp4");
        version(s, a, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion v2 = version(s, a, 2, ReviewPipelineStatus.READY, null);
        assetRepository.setCurrentVersion(a.getId(), v2.getId());
        ShareLink staffLink = shareLink(s);
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), staffLink.getId(), a.getId());

        perform(post("/api/v1/review/versions/" + v2.getId() + "/detach"), s.staff()).andExpect(status().isCreated());

        assertNull(shareLinkRepository.findById(staffLink.getId()).orElseThrow().getRevokedAt());
        assertEquals(TaskStatusCatalog.REVIEW_A2, taskRepository.findById(task.getId()).orElseThrow().getStatus());
    }

    /** ...and detaching the head the client was sent is V7 too (R5, W3 fix). */
    @Test
    void detachingTheHeadTheClientWasSentRevokesTheirLink() throws Exception {
        Scene s = scene();
        Task task = sentTask(s);
        ReviewAsset a = taskAsset(s, task, "cut.mp4");
        ReviewVersion v1 = version(s, a, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion v2 = version(s, a, 2, ReviewPipelineStatus.READY, null);
        assetRepository.setCurrentVersion(a.getId(), v2.getId());
        ShareLink clientLink = clientLink(s, task, a);

        perform(post("/api/v1/review/versions/" + v2.getId() + "/detach"), s.staff()).andExpect(status().isCreated());

        assertTrue(shareLinkRepository.findById(clientLink.getId()).orElseThrow().getRevokedAt() != null);
        assertEquals(1, readyPublicationsFor(v1.getId()), "the V7 bridge");
    }

    @Test
    void aRunningVersionCannotBeTrashedAndAForeignVersionLooksLikeAFakeId() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "cut.mp4", ReviewMediaKind.VIDEO);
        version(s, a, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion uploading = version(s, a, 2, ReviewPipelineStatus.UPLOADING, null);

        trashItems(s.staff(), s, "VERSION", uploading.getId()).andExpect(status().isConflict()).andExpect(code(1330));
        assertEquals(null, versionRepository.findById(uploading.getId()).orElseThrow().getDeletedAt());

        Scene other = scene();
        ReviewAsset theirs = asset(other, "theirs.mp4", ReviewMediaKind.VIDEO);
        ReviewVersion theirVersion = version(other, theirs, 1, ReviewPipelineStatus.READY, null);
        trashItems(s.staff(), s, "VERSION", theirVersion.getId())
                .andExpect(code(ErrorCode.REVIEW_ACCESS_DENIED.getCode()));
        assertEquals(null, versionRepository.findById(theirVersion.getId()).orElseThrow().getDeletedAt());
    }

    @Test
    void selectingEveryLiveVersionTrashesTheWholeAssetInsteadOfLeavingItEmpty() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "single.png", ReviewMediaKind.IMAGE);
        ReviewVersion only = version(s, a, 1, ReviewPipelineStatus.READY, null);
        assetRepository.setCurrentVersion(a.getId(), only.getId());

        JsonNode deleted = dataOf(trashItems(s.staff(), s, "VERSION", only.getId()).andExpect(status().isOk()));
        assertEquals(1, deleted.path("assets").asInt());
        assertTrue(assetRepository.findById(a.getId()).orElseThrow().getDeletedAt() != null);

        JsonNode trash = dataOf(perform(get("/api/v1/review/trash?workspaceId=" + s.workspace().getId()), s.staff())
                .andExpect(status().isOk()));
        assertEquals(1, trash.path("items").size(), "một dòng ASSET — version của asset đã xoá đi theo nó, không có dòng riêng");
        assertEquals("ASSET", trash.path("items").get(0).path("type").asString());
    }

    /**
     * Version xoá lẻ ở lượt 1, cả asset xoá ở lượt 2: khôi phục version trước ⇒ 1336. Khôi phục asset ⇒ counter cộng lại cả
     * mục lẫn byte (N31 cho ASSET); rồi version khôi phục được, head không tiến (bản số nhỏ hơn) ⇒ không bridge.
     */
    @Test
    void restoringAVersionWhoseAssetIsInTheTrashIs1336AndCountersComeBackForWholeAssets() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "cut.mp4", ReviewMediaKind.VIDEO);
        ReviewVersion v1 = version(s, a, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion v2 = version(s, a, 2, ReviewPipelineStatus.READY, null);
        assetRepository.setCurrentVersion(a.getId(), v2.getId());
        ReviewFolder before = rootOf(s);

        trashItems(s.staff(), s, "VERSION", v1.getId()).andExpect(status().isOk());
        trashItems(s.staff(), s, "ASSET", a.getId()).andExpect(status().isOk());
        assertEquals(before.getItemCount() - 1, rootOf(s).getItemCount());

        restoreItems(s.staff(), s, "VERSION", v1.getId()).andExpect(status().isConflict()).andExpect(code(1336));
        assertTrue(versionRepository.findById(v1.getId()).orElseThrow().getDeletedAt() != null);

        restoreItems(s.staff(), s, "ASSET", a.getId()).andExpect(status().isOk());
        assertEquals(before.getItemCount(), rootOf(s).getItemCount(), "khôi phục asset cộng lại mục (N31)");
        assertEquals(before.getTotalSizeBytes() - 100, rootOf(s).getTotalSizeBytes(), "v1 vẫn trong thùng rác");

        restoreItems(s.staff(), s, "VERSION", v1.getId()).andExpect(status().isOk());
        assertEquals(before.getTotalSizeBytes(), rootOf(s).getTotalSizeBytes());
        assertEquals(v2.getId(), assetRepository.findById(a.getId()).orElseThrow().getCurrentVersionId());
        assertEquals(0, readyPublicationsFor(v1.getId()) + readyPublicationsFor(v2.getId()), "head không tiến ⇒ không bridge");
    }

    // ================================================================================ H5 · tách version

    @Test
    void detachingTheHeadMakesANewAssetNextToItAndMovesTheSourceHeadBack() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "cut.mp4", ReviewMediaKind.VIDEO);
        version(s, a, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion v2 = version(s, a, 2, ReviewPipelineStatus.READY, null);
        ReviewVersion v3 = version(s, a, 3, ReviewPipelineStatus.READY, null);
        assetRepository.setCurrentVersion(a.getId(), v3.getId());
        ReviewFolder before = rootOf(s);

        JsonNode data = dataOf(perform(post("/api/v1/review/versions/" + v3.getId() + "/detach"), s.staff())
                .andExpect(status().isCreated()));

        assertEquals("cut (2).mp4", data.path("asset").path("name").asString(), "tên = fileName, trùng ⇒ ' (2)' trước đuôi");
        String detachedId = data.path("asset").path("id").asString();
        assertEquals(v3.getId(), data.path("asset").path("currentVersionId").asString());
        ReviewVersion moved = versionRepository.findById(v3.getId()).orElseThrow();
        assertEquals(detachedId, moved.getAssetId());
        assertEquals(3, moved.getVersionNumber(), "giữ versionNumber");
        assertEquals(v2.getId(), data.path("sourceAsset").path("currentVersionId").asString(), "head nguồn lùi về v2");
        assertEquals(before.getItemCount() + 1, rootOf(s).getItemCount());
        assertEquals(0, readyPublicationsFor(v2.getId()) + readyPublicationsFor(v3.getId()), "tách không bridge");
    }

    @Test
    void detachRefusesTheLastLiveVersionARunningVersionAndOutsiders() throws Exception {
        Scene s = scene();
        ReviewAsset single = asset(s, "single.mp4", ReviewMediaKind.VIDEO);
        ReviewVersion only = version(s, single, 1, ReviewPipelineStatus.READY, null);
        version(s, single, 2, ReviewPipelineStatus.READY, LocalDateTime.now());

        perform(post("/api/v1/review/versions/" + only.getId() + "/detach"), s.staff())
                .andExpect(status().isConflict()).andExpect(code(1331));

        ReviewAsset busy = asset(s, "busy.mp4", ReviewMediaKind.VIDEO);
        version(s, busy, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion uploading = version(s, busy, 2, ReviewPipelineStatus.UPLOADING, null);
        perform(post("/api/v1/review/versions/" + uploading.getId() + "/detach"), s.staff()).andExpect(code(1330));

        perform(post("/api/v1/review/versions/" + only.getId() + "/detach"), scene().staff()).andExpect(code(1314));
        assertEquals(single.getId(), versionRepository.findById(only.getId()).orElseThrow().getAssetId());
    }

    // ================================================================================ H5 · gộp stack

    @Test
    void stackingMovesEveryVersionRenumbersThemMovesSubscriptionsAndRemovesTheSource() throws Exception {
        Scene s = scene();
        ReviewAsset target = asset(s, "final.mp4", ReviewMediaKind.VIDEO);
        version(s, target, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion t2 = version(s, target, 2, ReviewPipelineStatus.READY, null);
        assetRepository.setCurrentVersion(target.getId(), t2.getId());
        ReviewAsset source = asset(s, "alt.mp4", ReviewMediaKind.VIDEO);
        ReviewVersion s1 = version(s, source, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion s2 = version(s, source, 2, ReviewPipelineStatus.READY, LocalDateTime.now());
        ShareLink link = shareLink(s);
        String only = "only_" + UUID.randomUUID() + "@example.com";
        String both = "both_" + UUID.randomUUID() + "@example.com";
        subscribe(link, source, only);
        subscribe(link, source, both);
        subscribe(link, target, both);
        ReviewFolder before = rootOf(s);

        JsonNode data = dataOf(stack(s.staff(), target.getId(), source.getId(), null).andExpect(status().isOk()));

        List<String> merged = new ArrayList<>();
        data.path("mergedVersionIds").forEach(id -> merged.add(id.asString()));
        assertEquals(List.of(s1.getId(), s2.getId()), merged);
        assertTrue(assetRepository.findById(source.getId()).isEmpty(), "nguồn rỗng bị xoá cứng, không xoá mềm");
        assertEquals(3, versionRepository.findById(s1.getId()).orElseThrow().getVersionNumber());
        ReviewVersion trashedMoved = versionRepository.findById(s2.getId()).orElseThrow();
        assertEquals(4, trashedMoved.getVersionNumber());
        assertEquals(target.getId(), trashedMoved.getAssetId());
        assertTrue(trashedMoved.getDeletedAt() != null, "bản trong thùng rác dời theo và vẫn trong thùng rác");
        assertEquals(s1.getId(), data.path("asset").path("currentVersionId").asString(), "head đích = READY sống số lớn nhất");
        assertEquals(1, readyPublicationsFor(s1.getId()), "head đích tiến lên ⇒ bridge Q-RV-20");
        assertTrue(guestSubscriptionRepository.findByEmailAndAssetId(only, target.getId()).isPresent(), "đăng ký dời sang đích");
        assertTrue(guestSubscriptionRepository.findByEmailAndAssetId(both, target.getId()).isPresent());
        assertEquals(before.getItemCount() - 1, rootOf(s).getItemCount());
        assertEquals(before.getTotalSizeBytes(), rootOf(s).getTotalSizeBytes(), "cùng thư mục: byte chỉ đổi chủ");
    }

    @Test
    void stackRefusesSameAssetOtherKindOtherTaskSharedSourceRunningVersionsStaleRowVersionAndOutsiders() throws Exception {
        Scene s = scene();
        ReviewAsset target = asset(s, "t.mp4", ReviewMediaKind.VIDEO);
        version(s, target, 1, ReviewPipelineStatus.READY, null);

        stack(s.staff(), target.getId(), target.getId(), null).andExpect(status().isBadRequest()).andExpect(code(1332));

        ReviewAsset image = asset(s, "i.png", ReviewMediaKind.IMAGE);
        version(s, image, 1, ReviewPipelineStatus.READY, null);
        stack(s.staff(), target.getId(), image.getId(), null).andExpect(code(1332));

        ReviewAsset tasked = assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(s.root().getId()).workspaceId(s.workspace().getId()).taskId(newTask(s).getId())
                .name("k.mp4").mediaKind(ReviewMediaKind.VIDEO).createdById(s.staff().getId()).build());
        version(s, tasked, 1, ReviewPipelineStatus.READY, null);
        stack(s.staff(), target.getId(), tasked.getId(), null).andExpect(code(1332));

        ReviewAsset busy = asset(s, "b.mp4", ReviewMediaKind.VIDEO);
        version(s, busy, 1, ReviewPipelineStatus.PROCESSING, null);
        stack(s.staff(), target.getId(), busy.getId(), null).andExpect(status().isConflict()).andExpect(code(1330));

        ReviewAsset shared = asset(s, "sh.mp4", ReviewMediaKind.VIDEO);
        version(s, shared, 1, ReviewPipelineStatus.READY, null);
        shareLinkItemRepository.saveAndFlush(ShareLinkItem.builder()
                .shareLinkId(shareLink(s).getId()).assetId(shared.getId()).createdAt(LocalDateTime.now()).build());
        stack(s.staff(), target.getId(), shared.getId(), null).andExpect(status().isConflict()).andExpect(code(1333));

        ReviewAsset fine = asset(s, "f.mp4", ReviewMediaKind.VIDEO);
        version(s, fine, 1, ReviewPipelineStatus.READY, null);
        int rowVersion = assetRepository.findById(target.getId()).orElseThrow().getRowVersion();
        stack(s.staff(), target.getId(), fine.getId(), rowVersion + 7).andExpect(code(1317));
        stack(scene().staff(), target.getId(), fine.getId(), null).andExpect(code(1314));

        for (ReviewAsset kept : List.of(image, tasked, busy, shared, fine)) {
            assertTrue(assetRepository.findById(kept.getId()).isPresent(), "lượt bị từ chối không xoá nguồn " + kept.getName());
        }
    }

    // ================================================================================ H8 · workspace không ACTIVE

    /** Ranh giới F08 F6 cho mọi route H: ghi đòi workspace ACTIVE (1109), đọc chỉ cần là thành viên. */
    @Test
    void aWorkspaceInTheTrashBlocksEveryWriteButStillListsVersionsAndSignsDownloads() throws Exception {
        Scene s = scene();
        ReviewAsset a = asset(s, "cut.mp4", ReviewMediaKind.VIDEO);
        ReviewVersion v1 = version(s, a, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion v2 = version(s, a, 2, ReviewPipelineStatus.READY, null);
        assetRepository.setCurrentVersion(a.getId(), v2.getId());
        Workspace trashed = workspaceRepository.findById(s.workspace().getId()).orElseThrow();
        trashed.setStatus(WorkspaceStatus.SOFT_DELETED);
        workspaceRepository.saveAndFlush(trashed);

        rename(s.staff(), a.getId(), "renamed.mp4", null).andExpect(code(1109));
        perform(post("/api/v1/review/versions/" + v1.getId() + "/detach"), s.staff()).andExpect(code(1109));
        trashItems(s.staff(), s, "VERSION", v1.getId()).andExpect(code(1109));

        perform(get("/api/v1/review/assets/" + a.getId() + "/versions"), s.staff()).andExpect(status().isOk());
        perform(get("/api/v1/review/versions/" + v2.getId() + "/download-url"), s.staff()).andExpect(status().isOk());
        assertEquals("cut.mp4", assetRepository.findById(a.getId()).orElseThrow().getName());
        assertEquals(a.getId(), versionRepository.findById(v1.getId()).orElseThrow().getAssetId());
    }

    // ================================================================================ editor scope

    /**
     * Editor scope: an editor lists and downloads the versions of their own task's file only — any other file of the
     * workspace answers like a missing one (1314) — and every file write is an admin's (WORKSPACE_ACCESS_DENIED).
     */
    @Test
    void anEditorReadsOnlyTheirTasksFileAndWritesNothing() throws Exception {
        Scene s = scene();
        Task task = taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID()).workspaceId(s.workspace().getId()).profileId(s.workspace().getProfileId())
                .status(TaskStatusCatalog.IN_PROGRESS).assigneeId(s.editor().getId())
                .isArchived(false).version(0).build());
        ReviewAsset mine = assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(s.root().getId()).workspaceId(s.workspace().getId()).taskId(task.getId())
                .name("mine.mp4").mediaKind(ReviewMediaKind.VIDEO).createdById(s.editor().getId()).build());
        ReviewVersion mineV1 = version(s, mine, 1, ReviewPipelineStatus.READY, null);
        ReviewVersion mineV2 = version(s, mine, 2, ReviewPipelineStatus.READY, null);
        assetRepository.setCurrentVersion(mine.getId(), mineV2.getId());
        ReviewAsset library = asset(s, "library.mp4", ReviewMediaKind.VIDEO);
        ReviewVersion libraryV1 = version(s, library, 1, ReviewPipelineStatus.READY, null);
        assetRepository.setCurrentVersion(library.getId(), libraryV1.getId());

        perform(get("/api/v1/review/assets/" + mine.getId() + "/versions"), s.editor()).andExpect(status().isOk());
        perform(get("/api/v1/review/versions/" + mineV2.getId() + "/download-url"), s.editor()).andExpect(status().isOk());
        perform(get("/api/v1/review/assets/" + library.getId() + "/versions"), s.editor())
                .andExpect(status().isNotFound()).andExpect(code(1314));
        perform(get("/api/v1/review/versions/" + libraryV1.getId() + "/download-url"), s.editor())
                .andExpect(status().isNotFound()).andExpect(code(1314));

        int denied = ErrorCode.WORKSPACE_ACCESS_DENIED.getCode();
        rename(s.editor(), mine.getId(), "renamed.mp4", null).andExpect(status().isForbidden()).andExpect(code(denied));
        perform(post("/api/v1/review/versions/" + mineV1.getId() + "/detach"), s.editor())
                .andExpect(status().isForbidden()).andExpect(code(denied));
        stack(s.editor(), mine.getId(), library.getId(), null).andExpect(status().isForbidden()).andExpect(code(denied));
        trashItems(s.editor(), s, "VERSION", mineV1.getId()).andExpect(status().isForbidden()).andExpect(code(denied));
        perform(get("/api/v1/review/trash?workspaceId=" + s.workspace().getId()), s.editor())
                .andExpect(status().isForbidden()).andExpect(code(denied));

        assertEquals("mine.mp4", assetRepository.findById(mine.getId()).orElseThrow().getName());
        assertEquals(mine.getId(), versionRepository.findById(mineV1.getId()).orElseThrow().getAssetId());
        assertNull(versionRepository.findById(mineV1.getId()).orElseThrow().getDeletedAt());
        assertNull(assetRepository.findById(library.getId()).orElseThrow().getDeletedAt(), "stack didn't consume it");
    }

    // ================================================================================ fixtures

    /**
     * Editor scope: renaming, detaching, stacking and the explorer trash are admin-only for an editor, so {@code staff}
     * (who does the file work in these tests) is a workspace ADMIN; {@code editor} is a real MEMBER for the scope test.
     */
    private record Scene(Workspace workspace, User staff, User editor, ReviewFolder root) {
    }

    private Scene scene() {
        String suffix = UUID.randomUUID().toString();
        User staff = userRepository.save(User.builder()
                .username("h3_" + suffix).email("h3_" + suffix + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        User editor = userRepository.save(User.builder()
                .username("h3e_" + suffix).email("h3e_" + suffix + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + suffix).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("WS_" + suffix).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(staff.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());
        ReviewFolder root = folderPathResolver.ensureRootFolder(workspace.getId(), staff.getId());
        return new Scene(workspace, staff, editor, root);
    }

    private ReviewAsset asset(Scene s, String name, ReviewMediaKind kind) {
        return assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(s.root().getId()).workspaceId(s.workspace().getId())
                .name(name).mediaKind(kind).createdById(s.staff().getId()).build());
    }

    private ReviewVersion version(Scene s, ReviewAsset asset, int number, ReviewPipelineStatus status, LocalDateTime deletedAt) {
        boolean ready = status == ReviewPipelineStatus.READY;
        return versionRepository.saveAndFlush(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(number).workspaceId(s.workspace().getId())
                .fileName(asset.getName()).mediaKind(asset.getMediaKind())
                .mimeType(asset.getMediaKind() == ReviewMediaKind.VIDEO ? "video/mp4" : "image/png")
                .sizeBytes(100L).pipelineStatus(status)
                .reviewState(ready ? ReviewState.AWAITING_REVIEW : ReviewState.DRAFT)
                .uploaderId(s.staff().getId())
                .r2Key(ready ? "reviews/" + s.workspace().getId() + "/" + asset.getId() + "/" + UUID.randomUUID() + "/f" : null)
                .deletedAt(deletedAt).build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, User user) throws Exception {
        return mockMvc.perform(request.with(csrf()).header("Authorization", bearerFor(user)));
    }

    private ResultActions rename(User user, String assetId, String name, Integer expectedRowVersion) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        if (expectedRowVersion != null) {
            body.put("expectedRowVersion", expectedRowVersion);
        }
        return perform(patch("/api/v1/review/assets/" + assetId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)), user);
    }

    private JsonNode dataOf(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString()).path("data");
    }

    private static ResultMatcher code(int code) {
        return jsonPath("$.code").value(code);
    }

    private ResultActions trashItems(User user, Scene s, String type, String id) throws Exception {
        return perform(post("/api/v1/review/trash")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "workspaceId", s.workspace().getId(),
                        "items", List.of(Map.of("type", type, "id", id))))), user);
    }

    private ResultActions restoreItems(User user, Scene s, String type, String id) throws Exception {
        return perform(post("/api/v1/review/trash/restore")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "workspaceId", s.workspace().getId(),
                        "items", List.of(Map.of("type", type, "id", id))))), user);
    }

    private ResultActions stack(User user, String targetAssetId, String sourceAssetId, Integer expectedRowVersion)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("sourceAssetId", sourceAssetId);
        if (expectedRowVersion != null) {
            body.put("expectedRowVersion", expectedRowVersion);
        }
        return perform(post("/api/v1/review/assets/" + targetAssetId + "/stack")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)), user);
    }

    private ShareLink shareLink(Scene s) {
        return shareLinkRepository.saveAndFlush(ShareLink.builder()
                .slug("slug-" + UUID.randomUUID()).workspaceId(s.workspace().getId()).createdById(s.staff().getId()).build());
    }

    private void subscribe(ShareLink link, ReviewAsset asset, String email) {
        guestSubscriptionRepository.saveAndFlush(GuestSubscription.builder()
                .email(email).assetId(asset.getId()).shareLinkId(link.getId())
                .unsubscribeToken(UUID.randomUUID().toString()).build());
    }

    private Task newTask(Scene s) {
        return taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID()).workspaceId(s.workspace().getId()).profileId(s.workspace().getProfileId())
                .status(TaskStatusCatalog.ASSIGNED).assigneeId(s.staff().getId())
                .isArchived(false).version(0).build());
    }

    private ReviewFolder rootOf(Scene s) {
        return folderRepository.findById(s.root().getId()).orElseThrow();
    }

    /** A task with the client: A5, "awaiting client", the editor on it. */
    private Task sentTask(Scene s) {
        Task task = newTask(s);
        jdbcTemplate.update("UPDATE \"Task\" SET status = ?, \"clientReview\" = 'AWAITING', \"assigneeId\" = ? WHERE id = ?",
                TaskStatusCatalog.REVIEW_A5, s.editor().getId(), task.getId());
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private ReviewAsset taskAsset(Scene s, Task task, String name) {
        return assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(s.root().getId()).workspaceId(s.workspace().getId()).taskId(task.getId())
                .name(name).mediaKind(ReviewMediaKind.VIDEO).createdById(s.staff().getId()).build());
    }

    /** The task's live client link (what Approve &amp; send creates) holding {@code asset}. */
    private ShareLink clientLink(Scene s, Task task, ReviewAsset asset) {
        ShareLink link = shareLinkRepository.saveAndFlush(ShareLink.builder()
                .slug("client-" + UUID.randomUUID()).workspaceId(s.workspace().getId()).taskId(task.getId())
                .name("CLIENT_BOARD").createdById(s.staff().getId()).build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), link.getId(), asset.getId());
        return link;
    }

    private void awaitUntil(String what, java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Not within 15s: " + what);
            }
            Thread.sleep(50);
        }
    }

    /** Bản ghi event_publication của ReviewVersionReadyEvent cho version này (listener chạy hay chưa không quan trọng). */
    private int readyPublicationsFor(String versionId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM event_publication WHERE event_type LIKE ? AND serialized_event LIKE ?",
                Integer.class, "%ReviewVersionReadyEvent", "%" + versionId + "%");
        return count == null ? 0 : count;
    }
}
