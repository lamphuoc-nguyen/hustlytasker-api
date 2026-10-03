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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * RV Giai đoạn H6–H7 — copy dùng chung media (H6) và manifest tải cả thư mục (H7).
 *
 * <p>Dữ liệu dựng thẳng qua repository (đặt được head chưa READY, cây sâu 19, thư mục 500 con); mọi khẳng định đi qua HTTP thật.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewCopyManifestIntegrationTest {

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
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewFolderPathResolver folderPathResolver;
    @Autowired private TaskRepository taskRepository;

    // ================================================================================ H6 · copy

    @Test
    void copyingATreeSharesTheMediaSuffixesTheTopLevelAndSkipsAssetsWithoutAReadyHead() throws Exception {
        Scene s = scene();
        ReviewFolder footage = folder(s, s.root(), "Footage");
        ReviewFolder day1 = folder(s, footage, "Day 1");
        ReviewAsset a = asset(s, day1, "a.mp4", ReviewMediaKind.VIDEO);
        ReviewVersion aHead = headVersion(s, a, ReviewPipelineStatus.READY);
        ReviewAsset b = asset(s, day1, "b.mp4", ReviewMediaKind.VIDEO);
        headVersion(s, b, ReviewPipelineStatus.PROCESSING);
        ReviewAsset c = asset(s, s.root(), "c.png", ReviewMediaKind.IMAGE);
        ReviewVersion cHead = headVersion(s, c, ReviewPipelineStatus.READY);
        // AF C2: preview ảnh dùng chung như thumbnail — bản copy không được mất preview (khách tắt tải sẽ nhận 1341 mãi).
        cHead.setPreviewKey("reviews/" + s.workspace().getId() + "/previews/" + cHead.getId() + ".webp");
        cHead = versionRepository.saveAndFlush(cHead);

        JsonNode data = dataOf(copy(s, null, item("FOLDER", footage.getId()), item("ASSET", c.getId()))
                .andExpect(status().isCreated()));

        Map<String, String> copyOf = new HashMap<>();
        data.path("copied").forEach(n -> copyOf.put(n.path("sourceId").asString(), n.path("newId").asString()));
        assertEquals(4, copyOf.size(), "Footage, Day 1, a.mp4, c.png");
        List<String> skipped = new ArrayList<>();
        data.path("skippedAssetIds").forEach(n -> skipped.add(n.asString()));
        assertEquals(List.of(b.getId()), skipped, "head chưa READY ⇒ không có gì để dùng chung");

        ReviewFolder footageCopy = folderRepository.findById(copyOf.get(footage.getId())).orElseThrow();
        assertEquals("Footage (2)", footageCopy.getName(), "cấp đỉnh trùng tên ⇒ ' (2)'");
        assertEquals("/Footage (2)", footageCopy.getPath());
        ReviewFolder dayCopy = folderRepository.findById(copyOf.get(day1.getId())).orElseThrow();
        assertEquals("Day 1", dayCopy.getName(), "cấp dưới giữ tên");
        assertEquals(footageCopy.getId(), dayCopy.getParentId());
        assertEquals("/Footage (2)/Day 1", dayCopy.getPath());
        assertEquals(2, dayCopy.getDepth());

        ReviewAsset aCopy = assetRepository.findById(copyOf.get(a.getId())).orElseThrow();
        assertEquals(dayCopy.getId(), aCopy.getFolderId());
        assertEquals("a.mp4", aCopy.getName());
        assertNull(aCopy.getTaskId(), "bản copy không gắn task");
        ReviewVersion aCopyHead = versionRepository.findById(aCopy.getCurrentVersionId()).orElseThrow();
        assertEquals(aHead.getR2Key(), aCopyHead.getR2Key(), "dùng chung object R2");
        assertEquals(aHead.getThumbnailKey(), aCopyHead.getThumbnailKey());
        assertEquals(aHead.getMuxPlaybackId(), aCopyHead.getMuxPlaybackId(), "dùng chung playback Mux");
        assertNull(aCopyHead.getMuxAssetId(), "muxAssetId UNIQUE — ở lại bản gốc");
        assertEquals(ReviewPipelineStatus.READY, aCopyHead.getPipelineStatus());
        assertEquals(ReviewState.AWAITING_REVIEW, aCopyHead.getReviewState());
        assertEquals(1, aCopyHead.getVersionNumber());
        assertEquals(0, readyPublicationsFor(aCopyHead.getId()), "copy không lật task / không thu hồi link");
        assertEquals(aHead.getId(), assetRepository.findById(a.getId()).orElseThrow().getCurrentVersionId(), "nguồn nguyên vẹn");

        ReviewAsset cCopy = assetRepository.findById(copyOf.get(c.getId())).orElseThrow();
        assertEquals("c (2).png", cCopy.getName(), "tệp cấp đỉnh ⇒ ' (2)' TRƯỚC đuôi");
        assertEquals(cHead.getPreviewKey(), versionRepository.findById(cCopy.getCurrentVersionId()).orElseThrow().getPreviewKey(),
                "AF C2: bản copy dùng chung preview của nguồn");
        assertEquals(1, folderRepository.findById(dayCopy.getId()).orElseThrow().getItemCount());
    }

    @Test
    void copyRejectsTheRootACycleForeignItemsTooManyRowsAndTooDeepTreesWithoutCreatingAnything() throws Exception {
        Scene s = scene();
        ReviewFolder parent = folder(s, s.root(), "P");
        ReviewFolder child = folder(s, parent, "C");

        copy(s, null, item("FOLDER", s.root().getId())).andExpect(code(1320));
        copy(s, child.getId(), item("FOLDER", parent.getId())).andExpect(code(1319));
        Scene other = scene();
        copy(s, null, item("FOLDER", folder(other, other.root(), "T").getId())).andExpect(code(1314));
        copy(s, null, item("VERSION", UUID.randomUUID().toString())).andExpect(code(1314));

        ReviewFolder big = folder(s, s.root(), "Big");
        List<ReviewFolder> children = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            children.add(ReviewFolder.builder().workspaceId(s.workspace().getId()).parentId(big.getId()).name("c" + i)
                    .path("/Big/c" + i).depth(2).createdById(s.staff().getId()).build());
        }
        folderRepository.saveAllAndFlush(children);
        copy(s, null, item("FOLDER", big.getId())).andExpect(status().isBadRequest()).andExpect(code(1334));

        ReviewFolder deep = s.root();
        for (int i = 1; i <= 19; i++) {
            deep = folder(s, deep, "d" + i);
        }
        copy(s, deep.getId(), item("FOLDER", parent.getId())).andExpect(code(1318));

        Set<String> rootChildren = new HashSet<>();
        folderRepository.findByWorkspaceIdAndParentIdAndDeletedAtIsNullOrderByNameAsc(s.workspace().getId(), s.root().getId())
                .forEach(f -> rootChildren.add(f.getName()));
        assertEquals(Set.of("P", "Big", "d1"), rootChildren, "lượt bị từ chối không tạo gì");
    }

    // ================================================================================ H7 · manifest

    @Test
    void theManifestListsLiveReadyFilesUnderSanitizedDedupedPathsWithSignedDownloadUrls() throws Exception {
        Scene s = scene();
        ReviewFolder delivery = folder(s, s.root(), "Delivery");
        headVersion(s, asset(s, delivery, "cut.mp4", ReviewMediaKind.VIDEO), ReviewPipelineStatus.READY);
        headVersion(s, asset(s, delivery, "notes?.png", ReviewMediaKind.IMAGE), ReviewPipelineStatus.READY);
        headVersion(s, asset(s, delivery, "notes_.png", ReviewMediaKind.IMAGE), ReviewPipelineStatus.READY);
        ReviewFolder day1 = folder(s, delivery, "Day 1");
        ReviewAsset a = asset(s, day1, "a.mp4", ReviewMediaKind.VIDEO);
        headVersion(s, a, ReviewPipelineStatus.READY);
        headVersion(s, asset(s, day1, "b.mp4", ReviewMediaKind.VIDEO), ReviewPipelineStatus.PROCESSING);
        ReviewFolder old = folder(s, delivery, "Old");
        headVersion(s, asset(s, old, "gone.mp4", ReviewMediaKind.VIDEO), ReviewPipelineStatus.READY);
        old.setDeletedAt(LocalDateTime.now());
        folderRepository.saveAndFlush(old);

        JsonNode data = dataOf(manifest(s.staff(), delivery.getId(), null).andExpect(status().isOk()));

        List<String> paths = new ArrayList<>();
        data.path("files").forEach(f -> paths.add(f.path("relPath").asString()));
        assertEquals(List.of("cut.mp4", "notes_ (2).png", "notes_.png", "Day 1/a.mp4"), paths,
                "ký tự cấm ⇒ '_', trùng sau khi làm sạch ⇒ ' (2)' trước đuôi; bản chưa READY và cây trong thùng rác vắng");
        assertEquals(4, data.path("fileCount").asInt());
        assertEquals(400L, data.path("totalBytes").asLong());
        assertEquals("Delivery", data.path("folderName").asString());
        JsonNode nested = data.path("files").get(3);
        assertEquals(a.getId(), nested.path("assetId").asString());
        String url = URLDecoder.decode(nested.path("url").asString(), StandardCharsets.UTF_8);
        assertTrue(url.contains("ttlSeconds=900") && url.contains("filename=\"a.mp4\""), url);

        JsonNode root = dataOf(manifest(s.staff(), "root", s.workspace().getId()).andExpect(status().isOk()));
        List<String> rootPaths = new ArrayList<>();
        root.path("files").forEach(f -> rootPaths.add(f.path("relPath").asString()));
        assertTrue(rootPaths.contains("Delivery/Day 1/a.mp4"), rootPaths.toString());

        manifest(scene().staff(), delivery.getId(), null).andExpect(code(1314));
    }

    @Test
    void theManifestRefusesMoreThanAThousandFilesInsteadOfCuttingAndLimitsCallsPerUser() throws Exception {
        Scene s = scene();
        ReviewFolder huge = folder(s, s.root(), "Huge");
        List<ReviewAsset> assets = new ArrayList<>();
        for (int i = 0; i < 1001; i++) {
            assets.add(ReviewAsset.builder().folderId(huge.getId()).workspaceId(s.workspace().getId())
                    .name("f" + i + ".png").mediaKind(ReviewMediaKind.IMAGE).createdById(s.staff().getId()).build());
        }
        List<ReviewVersion> versions = new ArrayList<>();
        for (ReviewAsset saved : assetRepository.saveAllAndFlush(assets)) {
            versions.add(ReviewVersion.builder().assetId(saved.getId()).versionNumber(1).workspaceId(s.workspace().getId())
                    .fileName(saved.getName()).mediaKind(ReviewMediaKind.IMAGE).mimeType("image/png").sizeBytes(1L)
                    .pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                    .uploaderId(s.staff().getId()).r2Key("k/" + saved.getId()).build());
        }
        versionRepository.saveAllAndFlush(versions);
        jdbcTemplate.update("UPDATE \"ReviewAsset\" a SET \"currentVersionId\" = v.id FROM \"ReviewVersion\" v "
                + "WHERE v.\"assetId\" = a.id AND a.\"folderId\" = ?", huge.getId());

        manifest(s.staff(), huge.getId(), null).andExpect(status().isBadRequest()).andExpect(code(1335));

        Scene limited = scene();
        ReviewFolder small = folder(limited, limited.root(), "Small");
        for (int i = 0; i < 12; i++) {
            manifest(limited.staff(), small.getId(), null).andExpect(status().isOk());
        }
        manifest(limited.staff(), small.getId(), null).andExpect(code(ErrorCode.TOO_MANY_REQUESTS.getCode()));
    }

    // ================================================================================ editor scope

    /**
     * Editor scope: an editor downloads (manifest) only a folder that is wholly theirs — their task's folder — never the
     * root or a library folder (both answer like a missing folder), and can't copy anything (an admin's write).
     */
    @Test
    void anEditorGetsTheManifestOfTheirTaskFolderOnlyAndCannotCopy() throws Exception {
        Scene s = scene();
        Task task = taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID()).workspaceId(s.workspace().getId()).profileId(s.workspace().getProfileId())
                .status(TaskStatusCatalog.IN_PROGRESS).assigneeId(s.editor().getId())
                .isArchived(false).version(0).build());
        ReviewFolder taskFolder = folderPathResolver.ensureTaskFolder(s.root(), task.getId(), s.staff().getId());
        ReviewAsset cut = asset(s, taskFolder, "cut.mp4", ReviewMediaKind.VIDEO);
        headVersion(s, cut, ReviewPipelineStatus.READY);
        ReviewFolder library = folder(s, s.root(), "Library");
        headVersion(s, asset(s, library, "stock.mp4", ReviewMediaKind.VIDEO), ReviewPipelineStatus.READY);

        JsonNode mine = dataOf(manifest(s.editor(), taskFolder.getId(), null).andExpect(status().isOk()));
        assertEquals(1, mine.path("fileCount").asInt());
        assertEquals(cut.getId(), mine.path("files").get(0).path("assetId").asString());

        manifest(s.editor(), "root", s.workspace().getId()).andExpect(status().isNotFound()).andExpect(code(1314));
        manifest(s.editor(), library.getId(), null).andExpect(status().isNotFound()).andExpect(code(1314));

        long foldersBefore = folderRepository.count();
        mockMvc.perform(post("/api/v1/review/items/copy")
                        .with(csrf())
                        .header("Authorization", bearerFor(s.editor()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("workspaceId", s.workspace().getId(),
                                "targetFolderId", taskFolder.getId(), "items", List.of(item("ASSET", cut.getId()))))))
                .andExpect(status().isForbidden())
                .andExpect(code(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));
        assertEquals(foldersBefore, folderRepository.count());
        assertEquals(1, assetRepository.findAll().stream().filter(a -> taskFolder.getId().equals(a.getFolderId())).count(),
                "nothing copied");
    }

    // ================================================================================ fixtures

    /**
     * Editor scope: copy is an explorer write and the manifest of an arbitrary folder (or the root) is an admin's, so
     * {@code staff} — who does the file work in these tests — is a workspace ADMIN; {@code editor} is a real MEMBER.
     */
    private record Scene(Workspace workspace, User staff, User editor, ReviewFolder root) {
    }

    private Scene scene() {
        String suffix = UUID.randomUUID().toString();
        User staff = userRepository.save(User.builder()
                .username("h6_" + suffix).email("h6_" + suffix + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        User editor = userRepository.save(User.builder()
                .username("h6e_" + suffix).email("h6e_" + suffix + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + suffix).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("WS_" + suffix).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(staff.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(editor.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.MEMBER).build());
        return new Scene(workspace, staff, editor, folderPathResolver.ensureRootFolder(workspace.getId(), staff.getId()));
    }

    private ReviewFolder folder(Scene s, ReviewFolder parent, String name) {
        String path = parent.getPath().endsWith("/") ? parent.getPath() + name : parent.getPath() + "/" + name;
        return folderRepository.saveAndFlush(ReviewFolder.builder()
                .workspaceId(s.workspace().getId()).parentId(parent.getId()).name(name)
                .path(path).depth(parent.getDepth() + 1).createdById(s.staff().getId()).build());
    }

    private ReviewAsset asset(Scene s, ReviewFolder folder, String name, ReviewMediaKind kind) {
        return assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(s.workspace().getId())
                .name(name).mediaKind(kind).createdById(s.staff().getId()).build());
    }

    /** Version 1 làm head của asset. READY ⇒ có bản gốc R2 (+ thumbnail/playback/muxAssetId với video). */
    private ReviewVersion headVersion(Scene s, ReviewAsset asset, ReviewPipelineStatus status) {
        boolean ready = status == ReviewPipelineStatus.READY;
        boolean video = asset.getMediaKind() == ReviewMediaKind.VIDEO;
        String suffix = UUID.randomUUID().toString();
        ReviewVersion version = versionRepository.saveAndFlush(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(1).workspaceId(s.workspace().getId())
                .fileName(asset.getName()).mediaKind(asset.getMediaKind())
                .mimeType(video ? "video/mp4" : "image/png").sizeBytes(100L).pipelineStatus(status)
                .reviewState(ready ? ReviewState.AWAITING_REVIEW : ReviewState.DRAFT)
                .uploaderId(s.staff().getId())
                .r2Key(ready ? "reviews/" + s.workspace().getId() + "/" + asset.getId() + "/" + suffix + "/f" : null)
                .thumbnailKey(ready && video ? "thumb/" + suffix + ".jpg" : null)
                .muxPlaybackId(ready && video ? "pb-" + suffix : null)
                .muxAssetId(video ? "mux-" + suffix : null)
                .build());
        assetRepository.setCurrentVersion(asset.getId(), version.getId());
        return version;
    }

    private static Map<String, String> item(String type, String id) {
        return Map.of("type", type, "id", id);
    }

    @SafeVarargs
    private ResultActions copy(Scene s, String targetFolderId, Map<String, String>... items) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("workspaceId", s.workspace().getId());
        if (targetFolderId != null) {
            body.put("targetFolderId", targetFolderId);
        }
        body.put("items", List.of(items));
        return mockMvc.perform(post("/api/v1/review/items/copy")
                .with(csrf())
                .header("Authorization", bearerFor(s.staff()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions manifest(User user, String folderId, String workspaceId) throws Exception {
        String url = "/api/v1/review/folders/" + folderId + "/manifest" + (workspaceId == null ? "" : "?workspaceId=" + workspaceId);
        return mockMvc.perform(get(url).with(csrf()).header("Authorization", bearerFor(user)));
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private JsonNode dataOf(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString()).path("data");
    }

    private static ResultMatcher code(int code) {
        return jsonPath("$.code").value(code);
    }

    private int readyPublicationsFor(String versionId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM event_publication WHERE event_type LIKE ? AND serialized_event LIKE ?",
                Integer.class, "%ReviewVersionReadyEvent", "%" + versionId + "%");
        return count == null ? 0 : count;
    }
}
