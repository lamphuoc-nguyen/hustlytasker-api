package xyz.hustlytasker.review;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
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

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P6 Giai đoạn E + F — {@code deleteItems} · {@code listTrash} · {@code restoreItems}
 * ({@code Q-P6-3} = (b)).
 *
 * <h2>Vì sao {@code Clock} bị đóng băng</h2>
 * {@code deleteItems} đóng dấu {@code deletedAt} bằng {@code LocalDateTime.now(clock)}, và <b>mọi hàng
 * của một lượt gọi mang CÙNG một mốc</b>. Đó không phải chi tiết: nó chính là điều kiện biên mà con trỏ
 * keyset của {@code listTrash} phải chịu được, nên test phân trang dưới đây dựng đúng tình huống ấy có
 * chủ đích thay vì hy vọng nó không xảy ra.
 *
 * <p>⚠️ Luật {@code P6-12} áp nguyên văn: mọi mốc thời gian so với đồng hồ của service đều dẫn xuất từ
 * {@link #NOW}, không {@code LocalDateTime.now()} thật.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ReviewTrashIntegrationTest {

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

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 4, 10, 0);

    @MockitoBean private JavaMailSender javaMailSender;
    @MockitoBean private Clock clock;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private EntityManager em;

    @BeforeEach
    void setUp() {
        freezeAt(NOW);
    }

    // ─────────────────────────────────────────────────────────── E1 · deleteItems

    /**
     * E1 nguyên văn state diagram: <i>"deleteItems - quét cả subtree cùng deleteBatchId"</i>.
     *
     * <p>Cây dựng ba tầng có chủ đích — xoá folder gốc phải kéo theo folder CHÁU, không chỉ folder con.
     * Một BFS chỉ đi một tầng vẫn xanh nếu cây chỉ có hai tầng.
     */
    @Test
    void deletingAFolderSweepsTheWholeSubtreeUnderOneBatchId() throws Exception {
        Ws ws = newWorkspace("e1a");
        ReviewFolder root = newFolder(ws, null, "root", 0);
        ReviewFolder child = newFolder(ws, root, "child", 1);
        ReviewFolder grandChild = newFolder(ws, child, "grand", 2);
        ReviewAsset assetInRoot = newAsset(ws, root, "a-root");
        ReviewAsset assetInGrandChild = newAsset(ws, grandChild, "a-grand");
        newVersion(ws, assetInRoot, 1, 100L);
        newVersion(ws, assetInRoot, 2, 200L);
        newVersion(ws, assetInGrandChild, 1, 50L);

        var result = mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", root.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.folders").value(3))
                .andExpect(jsonPath("$.data.assets").value(2))
                .andExpect(jsonPath("$.data.versions").value(3))
                .andExpect(jsonPath("$.data.deleteBatchId").isNotEmpty())
                .andReturn();

        String batchId = jsonString(result, "deleteBatchId");
        em.clear();

        for (String folderId : List.of(root.getId(), child.getId(), grandChild.getId())) {
            ReviewFolder stored = folderRepository.findById(folderId).orElseThrow();
            assertEquals(NOW, stored.getDeletedAt(), "mọi hàng của một lượt mang CÙNG mốc từ bean Clock");
            assertEquals(batchId, stored.getDeleteBatchId(), "cùng MỘT deleteBatchId — F1 khôi phục theo khoá này");
            assertEquals(ws.owner().getId(), stored.getDeletedById());
        }
        for (String assetId : List.of(assetInRoot.getId(), assetInGrandChild.getId())) {
            assertEquals(batchId, assetRepository.findById(assetId).orElseThrow().getDeleteBatchId());
        }
        assertEquals(3, versionRepository.findAll().stream()
                .filter(v -> batchId.equals(v.getDeleteBatchId())).count(),
                "version phải được đóng dấu dù KHÔNG bao giờ nằm trong items[] — sweep của F16 quét theo version");
    }

    /** Xoá một asset lẻ không được đụng tới folder chứa nó. */
    @Test
    void deletingASingleAssetLeavesItsFolderAlive() throws Exception {
        Ws ws = newWorkspace("e1b");
        ReviewFolder folder = newFolder(ws, null, "root", 0);
        ReviewAsset asset = newAsset(ws, folder, "a");
        newVersion(ws, asset, 1, 10L);

        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "ASSET", asset.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.folders").value(0))
                .andExpect(jsonPath("$.data.assets").value(1))
                .andExpect(jsonPath("$.data.versions").value(1));

        em.clear();
        assertNull(folderRepository.findById(folder.getId()).orElseThrow().getDeletedAt());
        assertNotNull(assetRepository.findById(asset.getId()).orElseThrow().getDeletedAt());
    }

    /**
     * Hợp đồng idempotent, và điểm chính không phải "không lỗi" mà là <b>mẻ CŨ còn nguyên</b>.
     *
     * <p>Nếu lượt sau ghi đè {@code deleteBatchId} của hàng đã ở trong thùng rác, thì lượt khôi phục của
     * mẻ CŨ sẽ kéo theo cả những hàng nó chưa từng xoá — và người dùng nhận về một thư mục có thứ họ
     * tưởng đã bỏ đi. Đây là lý do {@code softDeleteBatch} mang {@code deletedAt IS NULL} trong WHERE.
     */
    @Test
    void deletingAgainKeepsTheEarlierBatchExactlyAsItWas() throws Exception {
        Ws ws = newWorkspace("e1c");
        ReviewFolder folder = newFolder(ws, null, "root", 0);
        ReviewAsset asset = newAsset(ws, folder, "a");
        newVersion(ws, asset, 1, 10L);

        var first = mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "ASSET", asset.getId())))
                .andExpect(status().isOk()).andReturn();
        String firstBatch = jsonString(first, "deleteBatchId");

        // Đồng hồ nhảy một ngày rồi xoá cả folder cha. Asset đã ở trong thùng rác ⇒ phải bị BỎ QUA.
        freezeAt(NOW.plusDays(1));
        var second = mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", folder.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.folders").value(1))
                .andExpect(jsonPath("$.data.assets").value(0))
                .andExpect(jsonPath("$.data.versions").value(0))
                .andReturn();
        String secondBatch = jsonString(second, "deleteBatchId");

        em.clear();
        ReviewAsset stored = assetRepository.findById(asset.getId()).orElseThrow();
        assertEquals(firstBatch, stored.getDeleteBatchId(), "mẻ cũ KHÔNG được ghi đè");
        assertEquals(NOW, stored.getDeletedAt(), "cửa sổ 30 ngày của mẻ cũ không được reset");
        assertEquals(NOW.plusDays(1), folderRepository.findById(folder.getId()).orElseThrow().getDeletedAt());
        assertTrue(!firstBatch.equals(secondBatch));
    }

    /**
     * Chọn LẠI đúng những mục đã nằm trong thùng rác — nhánh mà self-loop <i>"deleteItems lại"</i> của
     * state diagram vẽ, và là nhánh dễ để hở nhất.
     *
     * <p>Khác test trên ở chỗ hai mục được đưa THẲNG vào {@code items[]} chứ không đến qua đường subtree,
     * nên nó ghim đúng bộ lọc trên {@code rootFolders}/{@code rootAssets}. Không có nó, hai bộ lọc ấy
     * không test nào chạm tới: mọi đường khác đều đã bị chặn bởi finder {@code ...DeletedAtIsNull}.
     */
    @Test
    void reSelectingItemsAlreadyInTheTrashChangesNothing() throws Exception {
        Ws ws = newWorkspace("e1g");
        ReviewFolder folder = newFolder(ws, null, "root", 0);
        ReviewAsset asset = newAsset(ws, folder, "a");
        newVersion(ws, asset, 1, 10L);

        var first = mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", folder.getId())))
                .andExpect(status().isOk()).andReturn();
        String firstBatch = jsonString(first, "deleteBatchId");

        freezeAt(NOW.plusDays(2));
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content("{\"workspaceId\":\"" + ws.workspace().getId() + "\",\"items\":["
                                + "{\"type\":\"FOLDER\",\"id\":\"" + folder.getId() + "\"},"
                                + "{\"type\":\"ASSET\",\"id\":\"" + asset.getId() + "\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.folders").value(0))
                .andExpect(jsonPath("$.data.assets").value(0))
                .andExpect(jsonPath("$.data.versions").value(0));

        em.clear();
        assertEquals(firstBatch, folderRepository.findById(folder.getId()).orElseThrow().getDeleteBatchId());
        assertEquals(NOW, folderRepository.findById(folder.getId()).orElseThrow().getDeletedAt());
        assertEquals(firstBatch, assetRepository.findById(asset.getId()).orElseThrow().getDeleteBatchId());
        assertEquals(NOW, assetRepository.findById(asset.getId()).orElseThrow().getDeletedAt());
    }

    /**
     * Counter phi chuẩn hoá phải tiếp tục mô tả "mục CÒN SỐNG".
     *
     * <p>F06 chỉ bao giờ CỘNG vào hai cột này ({@code ReviewUploadServiceImpl}); Giai đoạn E là đường
     * xoá đầu tiên của dự án, nên nếu nó không trừ thì con số sai vĩnh viễn và lỗi đó là do chính giai
     * đoạn này gây ra.
     */
    @Test
    void deletingAnAssetBringsItsFoldersCountersBackDown() throws Exception {
        Ws ws = newWorkspace("e1d");
        ReviewFolder folder = newFolder(ws, null, "root", 0);
        ReviewAsset keep = newAsset(ws, folder, "keep");
        ReviewAsset drop = newAsset(ws, folder, "drop");
        newVersion(ws, keep, 1, 1_000L);
        newVersion(ws, drop, 1, 300L);
        newVersion(ws, drop, 2, 700L);
        folderRepository.addToCounters(folder.getId(), 2, 2_000L);
        em.clear();

        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "ASSET", drop.getId())))
                .andExpect(status().isOk());

        em.clear();
        ReviewFolder stored = folderRepository.findById(folder.getId()).orElseThrow();
        assertEquals(1, stored.getItemCount(), "một asset rời khỏi folder ⇒ itemCount giảm đúng 1");
        assertEquals(1_000L, stored.getTotalSizeBytes(),
                "trừ tổng MỌI version của asset (300 + 700), không chỉ version hiện hành");
    }

    /**
     * H2 (IDOR) — id của workspace khác phải nhận ĐÚNG response mà một id bịa nhận được.
     *
     * <p>Và lượt gọi đó không được xoá một phần: item hợp lệ đi kèm phải còn nguyên. Một API "xoá được
     * bao nhiêu thì xoá" ở đây nghĩa là người gọi không bao giờ biết mục nào đã không được xử lý.
     */
    @Test
    void anItemFromAnotherWorkspaceLooksExactlyLikeAFakeIdAndNothingIsDeleted() throws Exception {
        Ws mine = newWorkspace("e1e_mine");
        Ws theirs = newWorkspace("e1e_theirs");
        ReviewFolder myFolder = newFolder(mine, null, "mine", 0);
        ReviewFolder theirFolder = newFolder(theirs, null, "theirs", 0);

        String bodyWithForeignId = """
                {"workspaceId":"%s","items":[{"type":"FOLDER","id":"%s"},{"type":"FOLDER","id":"%s"}]}
                """.formatted(mine.workspace().getId(), myFolder.getId(), theirFolder.getId());
        String bodyWithFakeId = """
                {"workspaceId":"%s","items":[{"type":"FOLDER","id":"%s"},{"type":"FOLDER","id":"%s"}]}
                """.formatted(mine.workspace().getId(), myFolder.getId(), UUID.randomUUID());

        var foreign = mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(mine.owner()))
                        .contentType("application/json").content(bodyWithForeignId))
                .andExpect(status().isForbidden()).andReturn();
        var fake = mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(mine.owner()))
                        .contentType("application/json").content(bodyWithFakeId))
                .andExpect(status().isForbidden()).andReturn();

        assertEquals(foreign.getResponse().getContentAsString(), fake.getResponse().getContentAsString());

        em.clear();
        assertNull(folderRepository.findById(myFolder.getId()).orElseThrow().getDeletedAt(),
                "không xoá một phần — mục hợp lệ đi kèm phải còn nguyên");
        assertNull(folderRepository.findById(theirFolder.getId()).orElseThrow().getDeletedAt());
    }

    /** Người không phải thành viên workspace không xoá được gì. */
    @Test
    void aNonMemberCannotDeleteAnything() throws Exception {
        Ws ws = newWorkspace("e1f");
        ReviewFolder folder = newFolder(ws, null, "root", 0);
        User outsider = newUser("e1f_outsider");

        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(outsider))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", folder.getId())))
                .andExpect(status().isForbidden());

        em.clear();
        assertNull(folderRepository.findById(folder.getId()).orElseThrow().getDeletedAt());
    }

    /**
     * E2 — đường GHI đòi workspace còn {@code ACTIVE}; đường ĐỌC thì không.
     *
     * <p>Hai nửa trong một test có chủ đích: ranh giới này là một quyết định (F08 F6), và tách ra hai
     * test sẽ để người sau sửa một nửa mà không thấy nửa kia.
     */
    @Test
    void aTrashedWorkspaceBlocksTheWriteButNotTheRead() throws Exception {
        Ws ws = newWorkspace("e2a");
        ReviewFolder folder = newFolder(ws, null, "root", 0);

        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", folder.getId())))
                .andExpect(status().isOk());

        Workspace workspace = workspaceRepository.findById(ws.workspace().getId()).orElseThrow();
        workspace.setStatus(WorkspaceStatus.SOFT_DELETED);
        workspaceRepository.saveAndFlush(workspace);
        em.clear();

        ReviewAsset orphan = newAsset(ws, folder, "later");
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "ASSET", orphan.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1109));

        mockMvc.perform(get("/api/v1/review/trash")
                        .param("workspaceId", ws.workspace().getId())
                        .header("Authorization", bearerFor(ws.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(folder.getId()));
    }

    // ─────────────────────────────────────────────────────────── E3 · listTrash

    @Test
    void listTrashShowsBothKindsNewestFirstAndSaysWhetherTheParentSurvived() throws Exception {
        Ws ws = newWorkspace("e3a");
        ReviewFolder aliveParent = newFolder(ws, null, "alive", 0);
        ReviewAsset assetUnderAliveParent = newAsset(ws, aliveParent, "a1");
        ReviewFolder doomedParent = newFolder(ws, null, "doomed", 0);
        ReviewFolder childOfDoomed = newFolder(ws, doomedParent, "child", 1);

        // Lượt 1 (sớm hơn): asset lẻ, cha vẫn sống.
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "ASSET", assetUnderAliveParent.getId())))
                .andExpect(status().isOk());

        // Lượt 2 (muộn hơn): cả cây — con sẽ có cha ĐÃ CHẾT.
        freezeAt(NOW.plusHours(1));
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", doomedParent.getId())))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/review/trash")
                        .param("workspaceId", ws.workspace().getId())
                        .header("Authorization", bearerFor(ws.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(3))
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist())
                // Mới xoá đứng trước: hai folder của lượt 2, rồi asset của lượt 1.
                .andExpect(jsonPath("$.data.items[2].id").value(assetUnderAliveParent.getId()))
                .andExpect(jsonPath("$.data.items[2].type").value("ASSET"))
                .andExpect(jsonPath("$.data.items[2].parentAlive").value(true))
                .andExpect(jsonPath("$.data.items[?(@.id=='" + childOfDoomed.getId() + "')].parentAlive")
                        .value(false))
                .andExpect(jsonPath("$.data.items[?(@.id=='" + doomedParent.getId() + "')].parentAlive")
                        .value(true));
    }

    /**
     * Test đắt giá nhất của E3, và nó dựng đúng ca xấu nhất: <b>SÁU hàng, HAI bảng, MỘT mốc
     * {@code deletedAt}</b>.
     *
     * <p>Đó là hành vi mặc định của {@code deleteItems} (một lượt = một {@code now(clock)}), nên
     * {@code deletedAt} một mình vô dụng để phân trang và toàn bộ thứ tự rơi về vế {@code id} — xuyên
     * qua hai bảng khác nhau. Một con trỏ chỉ mang {@code deletedAt} sẽ hoặc lặp vô hạn, hoặc nuốt mất
     * hàng, và cả hai đều im lặng.
     *
     * <p>Khẳng định là <b>hợp của các trang = đúng tập ban đầu, mỗi phần tử đúng một lần</b> — không
     * phải "có đủ số dòng".
     */
    @Test
    void keysetPagingNeverRepeatsNorSkipsARowEvenWhenEveryRowSharesOneTimestamp() throws Exception {
        Ws ws = newWorkspace("e3b");
        ReviewFolder holder = newFolder(ws, null, "holder", 0);
        List<String> expected = new ArrayList<>();
        List<String> folderIds = new ArrayList<>();
        List<String> assetIds = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ReviewFolder f = newFolder(ws, holder, "f" + i, 1);
            ReviewAsset a = newAsset(ws, holder, "a" + i);
            folderIds.add(f.getId());
            assetIds.add(a.getId());
            expected.add(f.getId());
            expected.add(a.getId());
        }

        StringBuilder items = new StringBuilder();
        folderIds.forEach(id -> items.append("{\"type\":\"FOLDER\",\"id\":\"").append(id).append("\"},"));
        assetIds.forEach(id -> items.append("{\"type\":\"ASSET\",\"id\":\"").append(id).append("\"},"));
        items.setLength(items.length() - 1);
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content("{\"workspaceId\":\"" + ws.workspace().getId() + "\",\"items\":["
                                + items + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.folders").value(3))
                .andExpect(jsonPath("$.data.assets").value(3));

        List<String> seen = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 10; page++) {
            var request = get("/api/v1/review/trash")
                    .param("workspaceId", ws.workspace().getId())
                    .param("limit", "2")
                    .header("Authorization", bearerFor(ws.owner()));
            if (cursor != null) {
                request = request.param("cursor", cursor);
            }
            String body = mockMvc.perform(request).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            seen.addAll(idsIn(body));
            cursor = cursorIn(body);
            if (cursor == null) {
                break;
            }
        }

        assertNull(cursor, "phải kết thúc bằng nextCursor null, không phải bằng trần vòng lặp");
        assertEquals(expected.size(), seen.size(), "không lặp và không nuốt hàng nào");
        assertEquals(new HashSet<>(expected), new HashSet<>(seen));
        assertEquals(seen.size(), new HashSet<>(seen).size(), "không dòng nào xuất hiện hai lần");
    }

    /**
     * Ca mà test trộn-hai-loại ở trên KHÔNG che, và mutation đã chứng minh điều đó: <b>một loại cạn
     * sớm</b>.
     *
     * <p>{@code listTrash} lấy {@code pageSize + 1} từ TỪNG bảng rồi trộn. Hạ xuống {@code pageSize} vẫn
     * xanh chừng nào hai loại còn xen kẽ nhau — vì phần trộn vẫn dư ra để {@code hasMore} đúng. Nó chỉ
     * sai khi mọi hàng còn lại nằm trong MỘT bảng: lúc đó {@code merged.size() == pageSize}, cờ
     * {@code hasMore} thành {@code false}, và <b>hàng cuối biến mất không dấu vết</b>.
     *
     * <p>Ba folder, KHÔNG asset nào, {@code limit=2} — dựng đúng ca đó.
     */
    @Test
    void pagingStillFindsTheLastRowWhenOnlyOneOfTheTwoKindsIsPresent() throws Exception {
        Ws ws = newWorkspace("e3e");
        ReviewFolder holder = newFolder(ws, null, "holder", 0);
        List<String> expected = new ArrayList<>();
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            ReviewFolder f = newFolder(ws, holder, "only" + i, 1);
            expected.add(f.getId());
            items.append("{\"type\":\"FOLDER\",\"id\":\"").append(f.getId()).append("\"},");
        }
        items.setLength(items.length() - 1);
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content("{\"workspaceId\":\"" + ws.workspace().getId() + "\",\"items\":["
                                + items + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.folders").value(3))
                .andExpect(jsonPath("$.data.assets").value(0));

        List<String> seen = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 10; page++) {
            var request = get("/api/v1/review/trash")
                    .param("workspaceId", ws.workspace().getId())
                    .param("limit", "2")
                    .header("Authorization", bearerFor(ws.owner()));
            if (cursor != null) {
                request = request.param("cursor", cursor);
            }
            String body = mockMvc.perform(request).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            seen.addAll(idsIn(body));
            cursor = cursorIn(body);
            if (cursor == null) {
                break;
            }
        }

        assertEquals(3, seen.size(), "hàng thứ ba KHÔNG được biến mất chỉ vì nó lẻ trang");
        assertEquals(new HashSet<>(expected), new HashSet<>(seen));
    }

    @Test
    void aGarbageCursorIsRejectedRatherThanSilentlyReturningPageOne() throws Exception {
        Ws ws = newWorkspace("e3c");

        mockMvc.perform(get("/api/v1/review/trash")
                        .param("workspaceId", ws.workspace().getId())
                        .param("cursor", "khong-phai-base64-hop-le!!")
                        .header("Authorization", bearerFor(ws.owner())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1228));
    }

    @Test
    void listTrashNeverLeaksAnotherWorkspacesRows() throws Exception {
        Ws mine = newWorkspace("e3d_mine");
        Ws theirs = newWorkspace("e3d_theirs");
        ReviewFolder theirFolder = newFolder(theirs, null, "theirs", 0);
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(theirs.owner()))
                        .contentType("application/json")
                        .content(deleteBody(theirs, "FOLDER", theirFolder.getId())))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/review/trash")
                        .param("workspaceId", mine.workspace().getId())
                        .header("Authorization", bearerFor(mine.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty());

        // Và người ngoài không đọc được thùng rác của workspace kia bằng cách gọi thẳng workspaceId của nó.
        mockMvc.perform(get("/api/v1/review/trash")
                        .param("workspaceId", theirs.workspace().getId())
                        .header("Authorization", bearerFor(mine.owner())))
                .andExpect(status().isForbidden());
    }

    // ─────────────────────────────────────────────────────────── F1 · restoreItems

    /**
     * F1 nguyên văn msg#20: <i>"clear deletedAt theo deleteBatchId"</i>.
     *
     * <p>Chọn <b>một</b> mục (folder cháu) và khẳng định <b>cả mẻ</b> sống lại — folder ông, folder cha,
     * asset, version. Nếu ai đó đổi sang khôi phục theo id lẻ, test này đỏ chứ không phải "vẫn chạy".
     */
    @Test
    void restoringOneItemBringsBackItsWholeBatch() throws Exception {
        Ws ws = newWorkspace("f1a");
        ReviewFolder root = newFolder(ws, null, "root", 0);
        ReviewFolder child = newFolder(ws, root, "child", 1);
        ReviewAsset asset = newAsset(ws, child, "a");
        ReviewVersion version = newVersion(ws, asset, 1, 42L);

        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", root.getId())))
                .andExpect(status().isOk());

        // Chỉ chọn ĐÚNG folder con — mẻ phải kéo cả cây lên.
        mockMvc.perform(post("/api/v1/review/trash/restore")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", child.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.restored.length()").value(3))
                .andExpect(jsonPath("$.data.versions").value(1))
                .andExpect(jsonPath("$.data.movedToRoot").isEmpty());

        em.clear();
        for (String id : List.of(root.getId(), child.getId())) {
            ReviewFolder stored = folderRepository.findById(id).orElseThrow();
            assertNull(stored.getDeletedAt());
            assertNull(stored.getDeleteBatchId(), "deleteBatchId phải được xoá, không chỉ deletedAt");
            assertNull(stored.getDeletedById());
        }
        assertNull(assetRepository.findById(asset.getId()).orElseThrow().getDeletedAt());
        assertNull(versionRepository.findById(version.getId()).orElseThrow().getDeletedAt());

        // Thùng rác rỗng lại — đường ĐỌC xác nhận, không chỉ đọc thẳng DB.
        mockMvc.perform(get("/api/v1/review/trash")
                        .param("workspaceId", ws.workspace().getId())
                        .header("Authorization", bearerFor(ws.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty());
    }

    /**
     * F2 + F4 — ca re-home, và nó được dựng theo cách <b>thật sự dựng được</b>.
     *
     * <p>⚠️ Kế hoạch F5 viết: <i>"xoá folder cha + con cùng batch → xoá cứng cha bằng tay → restore batch
     * → con về root"</i>. Ca đó <b>không dựng được</b> trong schema này: {@code ReviewFolder_parentId_fkey}
     * là {@code ON DELETE RESTRICT} (V1:4382), nên Postgres TỪ CHỐI xoá cứng một folder còn con. Xem
     * {@code P6-20}. Đường duy nhất để một mục mất chỗ đứng là <b>cha vẫn còn hàng nhưng ở lại thùng
     * rác</b>, và đó là điều test này dựng: xoá con TRƯỚC (mẻ 1), xoá cha SAU (mẻ 2), rồi chỉ khôi phục
     * mẻ 1.
     */
    @Test
    void anItemWhoseParentStaysInTheTrashComesBackAtTheRootAndSaysSo() throws Exception {
        Ws ws = newWorkspace("f2a");
        ReviewFolder parent = newFolder(ws, null, "parent", 0);
        ReviewFolder child = newFolder(ws, parent, "child", 1);
        ReviewFolder grandChild = newFolder(ws, child, "grand", 2);
        ReviewAsset assetUnderChild = newAsset(ws, child, "a");

        // Mẻ 1: chỉ cây con.
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", child.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.folders").value(2));

        // Mẻ 2: folder cha. `child` đã ở trong thùng rác nên KHÔNG bị hút vào mẻ này (hợp đồng E1).
        freezeAt(NOW.plusHours(1));
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", parent.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.folders").value(1));

        // Khôi phục mẻ 1: `child` mất chỗ đứng vì `parent` vẫn nằm trong thùng rác.
        mockMvc.perform(post("/api/v1/review/trash/restore")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", child.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.movedToRoot.length()").value(1))
                .andExpect(jsonPath("$.data.movedToRoot[0].id").value(child.getId()))
                .andExpect(jsonPath("$.data.movedToRoot[0].type").value("FOLDER"));

        em.clear();
        ReviewFolder rootFolder = folderRepository.findBySystemKey(
                xyz.hustlytasker.review.util.ReviewFolderPathResolver.rootSystemKey(ws.workspace().getId()))
                .orElseThrow();

        ReviewFolder movedChild = folderRepository.findById(child.getId()).orElseThrow();
        assertEquals(rootFolder.getId(), movedChild.getParentId(), "về thư mục gốc của workspace");
        assertTrue(movedChild.getOrphanedFromPurge(), "đánh dấu đã mất chỗ cũ — F16 D9.1 đặt cột này ra để thế");
        assertEquals("/" + movedChild.getName(), movedChild.getPath(),
                "path viết lại theo chỗ đứng MỚI (F4), và root là \"/\" nên không có dấu // thừa");
        assertEquals(1, movedChild.getDepth());

        // F4 — hậu duệ cũng phải được viết lại path, và KHÔNG bị đánh orphanedFromPurge.
        ReviewFolder movedGrandChild = folderRepository.findById(grandChild.getId()).orElseThrow();
        assertEquals(child.getId(), movedGrandChild.getParentId(), "cháu vẫn ở dưới cha nó");
        assertEquals(movedChild.getPath() + "/" + movedGrandChild.getName(), movedGrandChild.getPath());
        assertEquals(2, movedGrandChild.getDepth());
        assertFalse(movedGrandChild.getOrphanedFromPurge(),
                "hậu duệ KHÔNG mất cha — cha nó chỉ dọn nhà; đánh dấu cả cây làm cột này mất nghĩa");

        // Asset dưới `child` cũng không mồ côi: folder của nó vừa sống lại trong cùng mẻ.
        ReviewAsset storedAsset = assetRepository.findById(assetUnderChild.getId()).orElseThrow();
        assertEquals(child.getId(), storedAsset.getFolderId());
        assertFalse(storedAsset.getOrphanedFromPurge());
    }

    /** F2 — nhánh asset: folder của nó ở lại thùng rác thì asset về root và được báo trong movedToRoot. */
    @Test
    void anAssetWhoseFolderStaysInTheTrashComesBackAtTheRoot() throws Exception {
        Ws ws = newWorkspace("f2b");
        ReviewFolder folder = newFolder(ws, null, "folder", 0);
        ReviewAsset asset = newAsset(ws, folder, "a");
        newVersion(ws, asset, 1, 5L);

        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "ASSET", asset.getId())))
                .andExpect(status().isOk());
        freezeAt(NOW.plusHours(1));
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", folder.getId())))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/review/trash/restore")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "ASSET", asset.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.movedToRoot.length()").value(1))
                .andExpect(jsonPath("$.data.movedToRoot[0].type").value("ASSET"))
                .andExpect(jsonPath("$.data.versions").value(1));

        em.clear();
        ReviewFolder rootFolder = folderRepository.findBySystemKey(
                xyz.hustlytasker.review.util.ReviewFolderPathResolver.rootSystemKey(ws.workspace().getId()))
                .orElseThrow();
        ReviewAsset stored = assetRepository.findById(asset.getId()).orElseThrow();
        assertEquals(rootFolder.getId(), stored.getFolderId());
        assertTrue(stored.getOrphanedFromPurge());
    }

    /**
     * Va tên: trong lúc mục nằm trong thùng rác, tên của nó được tái dùng — hai partial unique index của
     * review đều loại hàng đã xoá mềm ra ({@code review_asset_name_per_folder} V1:3623).
     *
     * <p><b>OC C8 (Q-OC-12 = Q6 = (b), 2026-09-21)</b> — khôi phục phần làm được, mục va tên ở lại thùng rác và được liệt kê
     * trong {@code skipped[]} kèm lý do máy đọc (cùng khuôn {@code RestoreClientResponse} của lane Client). Trước C8: hỏng cả
     * lượt 1230, mục vô tội cùng mẻ cũng không về được.
     */
    @Test
    void aNameTakenWhileTheItemWasInTheTrashLeavesOnlyThatItemBehind() throws Exception {
        Ws ws = newWorkspace("f3a");
        ReviewFolder folder = newFolder(ws, null, "folder", 0);
        ReviewAsset original = newAsset(ws, folder, "clash");
        ReviewAsset companion = newAsset(ws, folder, "companion");

        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content("{\"workspaceId\":\"" + ws.workspace().getId() + "\",\"items\":["
                                + "{\"type\":\"ASSET\",\"id\":\"" + original.getId() + "\"},"
                                + "{\"type\":\"ASSET\",\"id\":\"" + companion.getId() + "\"}]}"))
                .andExpect(status().isOk());

        // Tên cũ được dùng lại (khác hoa thường — index so lower(name)) trong khi bản gốc còn nằm trong thùng rác.
        assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(ws.workspace().getId())
                .name(original.getName().toUpperCase(java.util.Locale.ROOT)).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(ws.owner().getId()).build());
        em.clear();

        mockMvc.perform(post("/api/v1/review/trash/restore")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "ASSET", original.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.restored.length()").value(1))
                .andExpect(jsonPath("$.data.restored[0].id").value(companion.getId()))
                .andExpect(jsonPath("$.data.skipped.length()").value(1))
                .andExpect(jsonPath("$.data.skipped[0].id").value(original.getId()))
                .andExpect(jsonPath("$.data.skipped[0].type").value("ASSET"))
                .andExpect(jsonPath("$.data.skipped[0].reason").value("DUPLICATE_NAME_WITH_LIVE"));

        em.clear();
        assertNotNull(assetRepository.findById(original.getId()).orElseThrow().getDeletedAt());
        assertNull(assetRepository.findById(companion.getId()).orElseThrow().getDeletedAt());
    }

    /** OC C8 — thư mục va tên ở lại thùng rác cùng CẢ cây con của nó (khôi phục con mà cha ở thùng rác là mục vô hình). */
    @Test
    void aFolderWhoseNameWasTakenStaysInTheTrashWithItsWholeSubtree() throws Exception {
        Ws ws = newWorkspace("c8tree");
        ReviewFolder top = newFolder(ws, null, "top", 0);
        ReviewFolder clash = newFolder(ws, top, "clash", 1);
        ReviewFolder child = newFolder(ws, clash, "child", 2);
        ReviewAsset inside = newAsset(ws, clash, "inside");
        ReviewAsset keep = newAsset(ws, top, "keep");

        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content("{\"workspaceId\":\"" + ws.workspace().getId() + "\",\"items\":["
                                + "{\"type\":\"FOLDER\",\"id\":\"" + clash.getId() + "\"},"
                                + "{\"type\":\"ASSET\",\"id\":\"" + keep.getId() + "\"}]}"))
                .andExpect(status().isOk());
        folderRepository.saveAndFlush(ReviewFolder.builder()
                .workspaceId(ws.workspace().getId()).parentId(top.getId())
                .name(clash.getName()).path(top.getPath() + "/" + clash.getName() + "-new").depth(1)
                .createdById(ws.owner().getId()).build());
        em.clear();

        mockMvc.perform(post("/api/v1/review/trash/restore")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "ASSET", keep.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.restored.length()").value(1))
                .andExpect(jsonPath("$.data.restored[0].id").value(keep.getId()))
                .andExpect(jsonPath("$.data.skipped.length()").value(3))
                .andExpect(jsonPath("$.data.skipped[?(@.id=='" + clash.getId() + "')].reason").value("DUPLICATE_NAME_WITH_LIVE"))
                .andExpect(jsonPath("$.data.skipped[?(@.id=='" + child.getId() + "')].reason").value("PARENT_SKIPPED"))
                .andExpect(jsonPath("$.data.skipped[?(@.id=='" + inside.getId() + "')].reason").value("PARENT_SKIPPED"));

        em.clear();
        assertNotNull(folderRepository.findById(clash.getId()).orElseThrow().getDeletedAt());
        assertNotNull(folderRepository.findById(child.getId()).orElseThrow().getDeletedAt());
        assertNotNull(assetRepository.findById(inside.getId()).orElseThrow().getDeletedAt());
        assertNull(assetRepository.findById(keep.getId()).orElseThrow().getDeletedAt());
    }

    /** OC C8 — hai mục TRONG lượt khôi phục trùng tên nhau: không chọn hộ bên thắng, cả hai ở lại (luật 1 của lane Client). */
    @Test
    void twoTrashedItemsFightingForTheSameNameBothStayWhileTheRestComesBack() throws Exception {
        Ws ws = newWorkspace("c8dup");
        ReviewFolder folder = newFolder(ws, null, "folder", 0);
        ReviewAsset first = newAsset(ws, folder, "dup");
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json").content(deleteBody(ws, "ASSET", first.getId())))
                .andExpect(status().isOk());
        ReviewAsset second = assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(ws.workspace().getId())
                .name(first.getName()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(ws.owner().getId()).build());
        ReviewAsset bystander = newAsset(ws, folder, "bystander");
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content("{\"workspaceId\":\"" + ws.workspace().getId() + "\",\"items\":["
                                + "{\"type\":\"ASSET\",\"id\":\"" + second.getId() + "\"},"
                                + "{\"type\":\"ASSET\",\"id\":\"" + bystander.getId() + "\"}]}"))
                .andExpect(status().isOk());
        em.clear();

        mockMvc.perform(post("/api/v1/review/trash/restore")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content("{\"workspaceId\":\"" + ws.workspace().getId() + "\",\"items\":["
                                + "{\"type\":\"ASSET\",\"id\":\"" + first.getId() + "\"},"
                                + "{\"type\":\"ASSET\",\"id\":\"" + second.getId() + "\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.restored.length()").value(1))
                .andExpect(jsonPath("$.data.restored[0].id").value(bystander.getId()))
                .andExpect(jsonPath("$.data.skipped.length()").value(2))
                .andExpect(jsonPath("$.data.skipped[0].reason").value("DUPLICATE_NAME_WITHIN_RESTORE"))
                .andExpect(jsonPath("$.data.skipped[1].reason").value("DUPLICATE_NAME_WITHIN_RESTORE"));

        em.clear();
        assertNotNull(assetRepository.findById(first.getId()).orElseThrow().getDeletedAt());
        assertNotNull(assetRepository.findById(second.getId()).orElseThrow().getDeletedAt());
        assertNull(assetRepository.findById(bystander.getId()).orElseThrow().getDeletedAt());
    }

    /** OC C8 — mọi mục của lượt đều va tên ⇒ vẫn 1230: một lỗi rõ ràng hữu ích hơn một 200 không khôi phục gì. */
    @Test
    void whenNothingCanComeBackTheRestoreIsStill1230() throws Exception {
        Ws ws = newWorkspace("c8none");
        ReviewFolder folder = newFolder(ws, null, "folder", 0);
        ReviewAsset lonely = newAsset(ws, folder, "lonely");
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json").content(deleteBody(ws, "ASSET", lonely.getId())))
                .andExpect(status().isOk());
        assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(ws.workspace().getId())
                .name(lonely.getName()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(ws.owner().getId()).build());
        em.clear();

        mockMvc.perform(post("/api/v1/review/trash/restore")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json").content(deleteBody(ws, "ASSET", lonely.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1230));
        em.clear();
        assertNotNull(assetRepository.findById(lonely.getId()).orElseThrow().getDeletedAt());
    }

    /** F1 — khôi phục một mục đang sống là no-op, không phải lỗi. */
    @Test
    void restoringSomethingThatIsNotInTheTrashChangesNothing() throws Exception {
        Ws ws = newWorkspace("f4a");
        ReviewFolder folder = newFolder(ws, null, "alive", 0);

        mockMvc.perform(post("/api/v1/review/trash/restore")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", folder.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.restored").isEmpty())
                .andExpect(jsonPath("$.data.movedToRoot").isEmpty())
                .andExpect(jsonPath("$.data.versions").value(0));
    }

    /** H2 (IDOR) — khôi phục mục của workspace khác nhận đúng response mà một id bịa nhận được. */
    @Test
    void restoringAnItemFromAnotherWorkspaceLooksExactlyLikeAFakeId() throws Exception {
        Ws mine = newWorkspace("f5_mine");
        Ws theirs = newWorkspace("f5_theirs");
        ReviewFolder theirFolder = newFolder(theirs, null, "theirs", 0);
        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(theirs.owner()))
                        .contentType("application/json")
                        .content(deleteBody(theirs, "FOLDER", theirFolder.getId())))
                .andExpect(status().isOk());

        var foreign = mockMvc.perform(post("/api/v1/review/trash/restore")
                        .with(csrf()).header("Authorization", bearerFor(mine.owner()))
                        .contentType("application/json")
                        .content(deleteBody(mine, "FOLDER", theirFolder.getId())))
                .andExpect(status().isForbidden()).andReturn();
        var fake = mockMvc.perform(post("/api/v1/review/trash/restore")
                        .with(csrf()).header("Authorization", bearerFor(mine.owner()))
                        .contentType("application/json")
                        .content(deleteBody(mine, "FOLDER", UUID.randomUUID().toString())))
                .andExpect(status().isForbidden()).andReturn();

        assertEquals(foreign.getResponse().getContentAsString(), fake.getResponse().getContentAsString());
        em.clear();
        assertNotNull(folderRepository.findById(theirFolder.getId()).orElseThrow().getDeletedAt());
    }

    /**
     * Biến một câu trong tài liệu thành một sự thật kiểm được: <b>không xoá cứng được folder cha khi con
     * còn hàng</b>.
     *
     * <p>Kế hoạch F5 dựng ca re-home bằng "xoá cứng cha bằng tay". Test này chứng minh bước đó
     * <b>không chạy được</b> — {@code ReviewFolder_parentId_fkey} là {@code ON DELETE RESTRICT}
     * (V1:4382) — nên nhánh "hàng cha biến mất" không phải nhánh có thật của hệ này, và ca re-home duy
     * nhất dựng được là "cha ở lại thùng rác". Không có test này thì {@code P6-20} chỉ là một câu đọc DDL.
     */
    @Test
    void postgresRefusesToHardDeleteAFolderThatStillHasAChild() {
        Ws ws = newWorkspace("f7a");
        ReviewFolder parent = newFolder(ws, null, "parent", 0);
        newFolder(ws, parent, "child", 1);
        em.clear();

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.dao.DataIntegrityViolationException.class,
                () -> folderRepository.deleteById(parent.getId()),
                "ON DELETE RESTRICT — nhánh \"cha bị xoá cứng\" mà kế hoạch F5 mô tả không dựng được");
    }

    // ─────────────────────────────────────────────────────────── P6-19 · thư mục hệ thống

    /**
     * ⚠️ Lỗ mà chính Giai đoạn E mở ra, tìm thấy khi build F, vá ngược vào E.
     *
     * <p>{@code ensureRootFolder} tra root bằng {@code findBySystemKey}, câu đó KHÔNG lọc
     * {@code deletedAt}. Bỏ root vào thùng rác ⇒ mọi upload sau đó rơi vào folder đã xoá, và root mới
     * KHÔNG dựng lại được vì {@code ReviewFolder_systemKey_key} là UNIQUE TOÀN CỤC. Không endpoint nào tự
     * gỡ được — đúng dạng bẫy một chiều mà {@code P6-11} đã trả giá ở lane Client.
     */
    @Test
    void theWorkspaceRootFolderCannotBePutInTheTrash() throws Exception {
        Ws ws = newWorkspace("f6a");
        ReviewFolder rootFolder = folderRepository.saveAndFlush(ReviewFolder.builder()
                .workspaceId(ws.workspace().getId()).parentId(null).name("Review").path("/").depth(0)
                .systemKey(xyz.hustlytasker.review.util.ReviewFolderPathResolver
                        .rootSystemKey(ws.workspace().getId()))
                .createdById(ws.owner().getId()).build());
        ReviewFolder normal = newFolder(ws, rootFolder, "normal", 1);
        em.clear();

        mockMvc.perform(post("/api/v1/review/trash")
                        .with(csrf()).header("Authorization", bearerFor(ws.owner()))
                        .contentType("application/json")
                        .content(deleteBody(ws, "FOLDER", rootFolder.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1229));

        em.clear();
        assertNull(folderRepository.findById(rootFolder.getId()).orElseThrow().getDeletedAt());
        assertNull(folderRepository.findById(normal.getId()).orElseThrow().getDeletedAt(),
                "và cả cây con của nó cũng không bị đụng tới");
    }

    // ─────────────────────────────────────────────────────────── helpers

    private record Ws(User owner, Workspace workspace) {
    }

    private Ws newWorkspace(String prefix) {
        User owner = newUser(prefix);
        Profile profile = profileRepository.save(Profile.builder().name("P_" + prefix + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.saveAndFlush(Workspace.builder()
                .name("WS_" + UUID.randomUUID())
                .profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE)
                .marketplaceOpen(false)
                .build());
        workspaceMemberRepository.saveAndFlush(WorkspaceMember.builder()
                .userId(owner.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.OWNER).build());
        return new Ws(owner, workspace);
    }

    private User newUser(String prefix) {
        String suffix = UUID.randomUUID().toString();
        return userRepository.save(User.builder()
                .username(prefix + "_" + suffix)
                .email(prefix + "_" + suffix + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private ReviewFolder newFolder(Ws ws, ReviewFolder parent, String name, int depth) {
        String unique = name + "_" + UUID.randomUUID();
        return folderRepository.saveAndFlush(ReviewFolder.builder()
                .workspaceId(ws.workspace().getId())
                .parentId(parent == null ? null : parent.getId())
                .name(unique)
                .path((parent == null ? "" : parent.getPath()) + "/" + unique)
                .depth(depth)
                .createdById(ws.owner().getId())
                .build());
    }

    private ReviewAsset newAsset(Ws ws, ReviewFolder folder, String name) {
        return assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(folder.getId())
                .workspaceId(ws.workspace().getId())
                .name(name + "_" + UUID.randomUUID())
                .mediaKind(ReviewMediaKind.VIDEO)
                .createdById(ws.owner().getId())
                .build());
    }

    private ReviewVersion newVersion(Ws ws, ReviewAsset asset, int number, long sizeBytes) {
        return versionRepository.saveAndFlush(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(number)
                .workspaceId(ws.workspace().getId())
                .fileName("v" + number + ".mp4").mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4").sizeBytes(sizeBytes)
                .pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(ws.owner().getId())
                .build());
    }

    private static String deleteBody(Ws ws, String type, String id) {
        return "{\"workspaceId\":\"" + ws.workspace().getId() + "\",\"items\":[{\"type\":\"" + type
                + "\",\"id\":\"" + id + "\"}]}";
    }

    private static String jsonString(org.springframework.test.web.servlet.MvcResult result, String field)
            throws Exception {
        String body = result.getResponse().getContentAsString();
        return body.split("\"" + field + "\":\"")[1].split("\"")[0];
    }

    /** Đọc id theo thứ tự xuất hiện trong body — thứ tự chính là thứ đang được kiểm. */
    private static List<String> idsIn(String body) {
        List<String> ids = new ArrayList<>();
        String itemsPart = body.substring(body.indexOf("\"items\":["));
        for (String chunk : itemsPart.split("\"id\":\"")) {
            int end = chunk.indexOf('"');
            if (end > 0 && !chunk.startsWith("[")) {
                ids.add(chunk.substring(0, end));
            }
        }
        return ids;
    }

    private static String cursorIn(String body) {
        int at = body.indexOf("\"nextCursor\":");
        if (at < 0 || body.startsWith("\"nextCursor\":null", at)) {
            return null;
        }
        String rest = body.substring(at + "\"nextCursor\":".length());
        if (rest.startsWith("null")) {
            return null;
        }
        return rest.substring(1, rest.indexOf('"', 1));
    }

    private void freezeAt(LocalDateTime utcMoment) {
        Instant instant = utcMoment.toInstant(ZoneOffset.UTC);
        org.mockito.Mockito.doReturn(instant).when(clock).instant();
        org.mockito.Mockito.doReturn(ZoneId.of("UTC")).when(clock).getZone();
        org.mockito.Mockito.doAnswer(inv -> Clock.fixed(instant, inv.getArgument(0)))
                .when(clock).withZone(any());
    }
}
