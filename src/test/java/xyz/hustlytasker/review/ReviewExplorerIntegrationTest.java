package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.entity.ShareLinkItem;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.util.ReviewFolderPathResolver;
import xyz.hustlytasker.support.AbstractIntegrationTest;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * RV Giai đoạn G — File Explorer I: cây (G2), tạo/chi tiết/đổi tên (G3), danh sách con (G4), group/ungroup (G7), di chuyển
 * (G8), cùng 4 quy ước Java-first có thể kiểm bằng hành vi: counter không bump {@code rowVersion} (3), thư mục task tra theo
 * {@code taskId} (4), {@code path} viết lại cả hậu duệ trong thùng rác (5), độ sâu ở di chuyển (6).
 *
 * <p>Dữ liệu cây dựng thẳng qua repository (nhanh, và đặt được những trạng thái API không cho tạo — độ sâu 19, hậu duệ trong
 * thùng rác); mọi khẳng định đi qua HTTP thật.
 */
class ReviewExplorerIntegrationTest extends AbstractIntegrationTest {

    private static final String TREE = "/api/v1/review/tree";
    private static final String FOLDERS = "/api/v1/review/folders";
    private static final String MOVE = "/api/v1/review/items/move";
    private static final String GROUP = "/api/v1/review/items/group";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private ReviewFolderPathResolver folderPathResolver;

    // ================================================================================ G2

    @Test
    void treeListsRootAndLiveFoldersWithHasChildrenAndRejectsOutsiders() throws Exception {
        Scene s = scene();
        String a = idOf(createFolder(s.staff(), s, null, "A"));
        String b = idOf(createFolder(s.staff(), s, a, "B"));
        trash(folder(s, find(a), "Trashed"));

        JsonNode tree = dataOf(mockMvc.perform(staff(get(TREE + "?workspaceId=" + s.workspace().getId()), s.staff()))
                .andExpect(status().isOk()).andReturn());
        Map<String, JsonNode> byId = new HashMap<>();
        tree.path("folders").forEach(n -> byId.put(n.path("id").asString(), n));
        assertEquals(3, byId.size(), "gốc + A + B; hàng trong thùng rác không có mặt");
        JsonNode root = byId.values().stream().filter(n -> absent(n.path("parentId"))).findFirst().orElseThrow();
        assertTrue(root.path("hasChildren").asBoolean());
        assertTrue(byId.get(a).path("hasChildren").asBoolean());
        assertFalse(byId.get(b).path("hasChildren").asBoolean());

        Scene other = scene();
        mockMvc.perform(staff(get(TREE + "?workspaceId=" + s.workspace().getId()), other.staff()))
                .andExpect(code(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));
    }

    // ================================================================================ G3

    @Test
    void createSuffixesCaseInsensitiveDuplicatesAndRejectsBadNamesDepthAndForeignParents() throws Exception {
        Scene s = scene();
        Scene other = scene();

        JsonNode first = dataOf(createFolder(s.staff(), s, null, "  Clips  ").andExpect(status().isCreated()).andReturn());
        assertEquals("Clips", first.path("name").asString());
        assertEquals("MANUAL", first.path("origin").asString());
        assertEquals(s.staff().getId(), first.path("createdById").asString());
        ReviewFolder stored = find(first.path("id").asString());
        assertEquals("/Clips", stored.getPath());
        assertEquals(1, stored.getDepth());
        assertEquals("clips (2)", dataOf(createFolder(s.staff(), s, null, "clips").andReturn()).path("name").asString());
        assertEquals("CLIPS (3)", dataOf(createFolder(s.admin(), s, null, "CLIPS").andReturn()).path("name").asString());

        createFolder(s.staff(), s, null, "a/b").andExpect(status().isBadRequest()).andExpect(code(1315));
        createFolder(s.staff(), s, null, "   ").andExpect(code(1315));
        createFolder(s.staff(), s, null, null).andExpect(code(1315));
        createFolder(s.staff(), s, null, "x".repeat(256)).andExpect(code(1315));

        ReviewFolder foreignParent = folder(other, root(other), "theirs");
        createFolder(s.staff(), s, foreignParent.getId(), "x").andExpect(status().isNotFound()).andExpect(code(1314));

        ReviewFolder deep = folderAt(s, root(s), "deep", 20, s.staff());
        createFolder(s.staff(), s, deep.getId(), "tooDeep").andExpect(status().isBadRequest()).andExpect(code(1318));
    }

    @Test
    void folderDetailHasRootFirstBreadcrumbAndOneCodeForForeignAndTrashed() throws Exception {
        Scene s = scene();
        Scene other = scene();
        ReviewFolder root = root(s);
        ReviewFolder a = folder(s, root, "A");
        ReviewFolder b = folder(s, a, "B");
        ReviewFolder c = folder(s, b, "C");

        JsonNode detail = detail(s.staff(), c.getId());
        assertEquals("C", detail.path("folder").path("name").asString());
        assertEquals(List.of(root.getId(), a.getId(), b.getId()), ids(detail.path("breadcrumb"), "id"));
        assertEquals(0, detail(s.staff(), root.getId()).path("breadcrumb").size());

        mockMvc.perform(staff(get(FOLDERS + "/" + c.getId()), other.staff()))
                .andExpect(status().isNotFound()).andExpect(code(1314));

        trash(b);
        JsonNode underTrashed = detail(s.staff(), c.getId());
        assertTrue(underTrashed.path("breadcrumb").get(2).path("deleted").asBoolean(), "tổ tiên trong thùng rác vẫn hiện, có cờ");
        trash(c);
        mockMvc.perform(staff(get(FOLDERS + "/" + c.getId()), s.staff())).andExpect(code(1314));
    }

    @Test
    void renameRejectsSiblingClashStaleVersionAndRootThenRewritesWholeSubtreePath() throws Exception {
        Scene s = scene();
        ReviewFolder root = root(s);
        ReviewFolder a = folder(s, root, "A");
        ReviewFolder b = folder(s, a, "B");
        ReviewFolder trashedGrandchild = folder(s, b, "C");
        trash(trashedGrandchild);
        folder(s, root, "Other");

        rename(s.staff(), a.getId(), Map.of("name", "other")).andExpect(status().isConflict()).andExpect(code(1316));
        rename(s.staff(), a.getId(), Map.of("name", "Renamed", "expectedRowVersion", a.getRowVersion() + 7))
                .andExpect(status().isConflict()).andExpect(code(1317));
        rename(s.admin(), root.getId(), Map.of("name", "X")).andExpect(code(1320));
        assertEquals("A", find(a.getId()).getName(), "ba lượt hỏng không ghi gì");

        JsonNode renamed = dataOf(rename(s.staff(), a.getId(), Map.of("name", "Renamed", "expectedRowVersion", a.getRowVersion()))
                .andExpect(status().isOk()).andReturn());
        assertEquals("Renamed", renamed.path("name").asString());
        assertEquals(a.getRowVersion() + 1, renamed.path("rowVersion").asInt());
        assertEquals("/Renamed", find(a.getId()).getPath());
        assertEquals("/Renamed/B", find(b.getId()).getPath());
        assertEquals("/Renamed/B/C", find(trashedGrandchild.getId()).getPath(), "quy ước 5: hậu duệ trong thùng rác cũng viết lại");

        JsonNode same = dataOf(rename(s.staff(), a.getId(), Map.of("name", "Renamed")).andExpect(status().isOk()).andReturn());
        assertEquals(renamed.path("rowVersion").asInt(), same.path("rowVersion").asInt(), "tên y hệt ⇒ không ghi, không bump");
        rename(s.staff(), a.getId(), Map.of("name", "RENAMED")).andExpect(status().isOk());
    }

    @Test
    void uploadCountersDoNotBumpRowVersionSoARenameWithTheListedVersionStillSucceeds() throws Exception {
        Scene s = scene();
        JsonNode created = dataOf(createFolder(s.staff(), s, null, "Inbox").andExpect(status().isCreated()).andReturn());
        String id = created.path("id").asString();
        int listed = created.path("rowVersion").asInt();

        // Đúng câu ReviewUploadServiceImpl gọi sau mỗi upload vào thư mục.
        folderRepository.addToCounters(id, 1, 1_000L);

        rename(s.staff(), id, Map.of("name", "Inbox 2", "expectedRowVersion", listed)).andExpect(status().isOk());
    }

    // ================================================================================ G4

    @Test
    void childrenPageThroughCursorForNameAndSizeAndReportLiveSubtreeCounts() throws Exception {
        Scene s = scene();
        ReviewFolder root = root(s);
        ReviewFolder f = folder(s, root, "F");
        ReviewFolder sub = folder(s, f, "Sub");
        asset(s, sub, "deep.mp4", 500L, true);
        trashAsset(asset(s, f, "gone.mp4", 9_999L, true));
        asset(s, f, "b.mp4", 100L, false);
        asset(s, f, "A.mp4", 300L, true);
        asset(s, f, "c.mp4", 200L, false);

        JsonNode firstPage = children(s.staff(), f.getId(), "?sort=name&dir=asc&limit=1");
        assertEquals(1, firstPage.path("folders").size(), "thư mục con chỉ ở trang đầu");
        JsonNode subNode = firstPage.path("folders").get(0);
        assertEquals(1, subNode.path("itemCount").asLong());
        assertEquals(500L, subNode.path("totalBytes").asLong());
        JsonNode tile = subNode.path("preview").path("tiles").get(0);
        assertEquals("VIDEO", tile.path("kind").asString());
        assertFalse(tile.path("thumbnailToken").asString().isBlank(), "video READY ⇒ vé thumbnail");
        JsonNode summary = firstPage.path("summary");
        assertEquals(1, summary.path("folderCount").asLong());
        assertEquals(3, summary.path("assetCount").asLong());
        assertEquals(1_100L, summary.path("totalBytes").asLong(), "cây con sống: 100+300+200+500, không tính asset trong thùng rác");

        List<String> byName = new ArrayList<>();
        JsonNode page = firstPage;
        while (true) {
            page.path("assets").forEach(n -> byName.add(n.path("name").asString()));
            if (absent(page.path("nextCursor"))) {
                break;
            }
            page = children(s.staff(), f.getId(), "?sort=name&dir=asc&limit=1&cursor=" + page.path("nextCursor").asString());
            assertEquals(0, page.path("folders").size());
        }
        assertEquals(List.of("A.mp4", "b.mp4", "c.mp4"), byName);

        List<Long> bySizeDesc = new ArrayList<>();
        page = children(s.staff(), f.getId(), "?sort=sizeBytes&dir=desc&limit=2");
        String nameCursor = firstPage.path("nextCursor").asString();
        while (true) {
            page.path("assets").forEach(n -> bySizeDesc.add(n.path("currentVersion").path("sizeBytes").asLong()));
            if (absent(page.path("nextCursor"))) {
                break;
            }
            page = children(s.staff(), f.getId(), "?sort=sizeBytes&dir=desc&limit=2&cursor=" + page.path("nextCursor").asString());
        }
        assertEquals(List.of(300L, 200L, 100L), bySizeDesc);

        JsonNode readyAsset = firstPage.path("assets").get(0);
        assertEquals(1, readyAsset.path("versionCount").asLong());
        assertFalse(readyAsset.path("currentVersion").path("playbackId").asString().isBlank());

        mockMvc.perform(staff(get(FOLDERS + "/" + f.getId() + "/children?cursor=rác"), s.staff())).andExpect(code(1322));
        mockMvc.perform(staff(get(FOLDERS + "/" + f.getId() + "/children?sort=sizeBytes&dir=asc&cursor=" + nameCursor), s.staff()))
                .andExpect(status().isBadRequest()).andExpect(code(1322));

        JsonNode atRoot = children(s.staff(), "root", "?workspaceId=" + s.workspace().getId());
        assertTrue(ids(atRoot.path("folders"), "id").contains(f.getId()));
    }

    // ================================================================================ G8

    @Test
    void moveRejectsCyclesDepthNameClashStaleVersionsAndRootWithoutMovingAnything() throws Exception {
        Scene s = scene();
        Scene other = scene();
        ReviewFolder root = root(s);
        ReviewFolder a = folder(s, root, "A");
        ReviewFolder b = folder(s, a, "B");

        move(s.staff(), s, b.getId(), item("FOLDER", a.getId(), null))
                .andExpect(status().isBadRequest()).andExpect(code(1319));
        move(s.staff(), s, a.getId(), item("FOLDER", a.getId(), null)).andExpect(code(1319));

        ReviewFolder target = folder(s, root, "T");
        asset(s, target, "clip.mp4", 1L, false);
        ReviewAsset x = asset(s, a, "other.mp4", 1L, false);
        ReviewAsset y = asset(s, a, "CLIP.mp4", 1L, false);
        move(s.staff(), s, target.getId(), item("ASSET", x.getId(), null), item("ASSET", y.getId(), null))
                .andExpect(status().isConflict()).andExpect(code(1316));
        assertEquals(a.getId(), findAsset(x.getId()).getFolderId(), "va tên ⇒ cả mẻ không dời");

        move(s.staff(), s, target.getId(), item("ASSET", x.getId(), x.getRowVersion() + 5))
                .andExpect(status().isConflict()).andExpect(code(1317));
        assertEquals(a.getId(), findAsset(x.getId()).getFolderId());

        // A có con B ⇒ chiều cao cây con 1 ⇒ 19 + 1 + 1 = 21 > 20 (quy ước 6 — hệ cũ không kiểm).
        ReviewFolder deepTarget = folderAt(s, root, "deep", 19, s.staff());
        move(s.staff(), s, deepTarget.getId(), item("FOLDER", a.getId(), null))
                .andExpect(status().isBadRequest()).andExpect(code(1318));
        assertEquals(root.getId(), find(a.getId()).getParentId());

        move(s.staff(), s, null, item("FOLDER", root.getId(), null)).andExpect(code(1320));
        ReviewAsset foreign = asset(other, root(other), "theirs.mp4", 1L, false);
        move(s.staff(), s, target.getId(), item("ASSET", foreign.getId(), null))
                .andExpect(status().isNotFound()).andExpect(code(1314));
    }

    @Test
    void moveRewritesSubtreePathsTransfersCountersAndReportsRowVersions() throws Exception {
        Scene s = scene();
        ReviewFolder root = root(s);
        ReviewFolder a = folder(s, root, "A");
        ReviewFolder b = folder(s, a, "B");
        ReviewFolder c = folder(s, b, "C");
        ReviewFolder d = folder(s, root, "D");
        ReviewAsset clip = asset(s, a, "clip.mp4", 700L, false);
        folderRepository.addToCounters(a.getId(), 1, 700L);
        ReviewAsset inside = asset(s, b, "inside.mp4", 5L, false);

        JsonNode moved = dataOf(move(s.staff(), s, d.getId(),
                item("FOLDER", b.getId(), b.getRowVersion()),
                item("ASSET", clip.getId(), clip.getRowVersion()),
                item("ASSET", inside.getId(), inside.getRowVersion()))
                .andExpect(status().isOk()).andReturn());
        assertEquals(3, moved.path("moved").size());

        ReviewFolder movedB = find(b.getId());
        assertEquals(d.getId(), movedB.getParentId());
        assertEquals("/D/B", movedB.getPath());
        assertEquals(2, movedB.getDepth());
        assertEquals("/D/B/C", find(c.getId()).getPath());
        assertEquals(3, find(c.getId()).getDepth());
        assertEquals(b.getRowVersion() + 1, rowVersionIn(moved, b.getId()));

        assertEquals(b.getId(), findAsset(inside.getId()).getFolderId(), "asset trong thư mục đang dời đi theo cha");
        assertEquals(inside.getRowVersion(), rowVersionIn(moved, inside.getId()));

        assertEquals(d.getId(), findAsset(clip.getId()).getFolderId());
        assertEquals(clip.getRowVersion() + 1, rowVersionIn(moved, clip.getId()));
        assertEquals(0, find(a.getId()).getItemCount());
        assertEquals(0L, find(a.getId()).getTotalSizeBytes());
        assertEquals(1, find(d.getId()).getItemCount());
        assertEquals(700L, find(d.getId()).getTotalSizeBytes());

        JsonNode again = dataOf(move(s.staff(), s, d.getId(), item("ASSET", clip.getId(), null)).andExpect(status().isOk()).andReturn());
        assertEquals(clip.getRowVersion() + 1, again.path("moved").get(0).path("rowVersion").asInt(), "đã ở đích ⇒ no-op");
    }

    // ================================================================================ G7

    @Test
    void groupGathersAssetsOfOneFolderIntoANewSuffixedFolder() throws Exception {
        Scene s = scene();
        ReviewFolder root = root(s);
        ReviewFolder f = folder(s, root, "F");
        folder(s, f, "Selects");
        ReviewAsset one = asset(s, f, "1.mp4", 10L, false);
        ReviewAsset two = asset(s, f, "2.mp4", 20L, false);
        ReviewAsset three = asset(s, folder(s, root, "E"), "3.mp4", 1L, false);

        group(s.staff(), s, List.of(one.getId(), three.getId()), "X").andExpect(status().isBadRequest()).andExpect(code(1326));
        group(s.staff(), s, List.of(one.getId(), one.getId()), "X").andExpect(code(1326));

        JsonNode grouped = dataOf(group(s.staff(), s, List.of(one.getId(), two.getId()), "selects")
                .andExpect(status().isCreated()).andReturn());
        String newId = grouped.path("folderId").asString();
        assertEquals("selects (2)", grouped.path("folder").path("name").asString());
        assertEquals(2, grouped.path("folder").path("itemCount").asLong());
        assertEquals(30L, grouped.path("folder").path("totalBytes").asLong());
        assertEquals(newId, findAsset(one.getId()).getFolderId());
        assertEquals(newId, findAsset(two.getId()).getFolderId());
        assertEquals("/F/selects (2)", find(newId).getPath());
    }

    @Test
    void ungroupReturnsAssetsToTheParentAndGuardsCreatorSubfoldersSharesClashesAndRoot() throws Exception {
        Scene s = scene();
        ReviewFolder root = root(s);
        ReviewFolder parent = folder(s, root, "P");

        // Editor scope: ungrouping is an explorer write, so an editor is refused — on an admin's folder and, with the old
        // creator exception gone, on one they created themselves.
        ReviewFolder adminsFolder = folderAt(s, parent, "AdminOwned", 2, s.admin());
        ungroup(s.editor(), adminsFolder.getId()).andExpect(status().isForbidden()).andExpect(code(1325));
        ReviewFolder editorsOwn = folderAt(s, parent, "EditorsOwn", 2, s.editor());
        ungroup(s.editor(), editorsOwn.getId()).andExpect(status().isForbidden()).andExpect(code(1325));
        assertTrue(folderRepository.findById(editorsOwn.getId()).isPresent());

        ReviewFolder mine = folder(s, parent, "Mine");
        ReviewAsset live = asset(s, mine, "live.mp4", 40L, false);
        ReviewAsset gone = asset(s, mine, "gone.mp4", 1L, false);
        trashAsset(gone);
        JsonNode result = dataOf(ungroup(s.staff(), mine.getId()).andExpect(status().isOk()).andReturn());
        assertEquals(List.of(live.getId()), strings(result.path("movedAssetIds")));
        assertEquals(parent.getId(), result.path("parentId").asString());
        assertTrue(folderRepository.findById(mine.getId()).isEmpty(), "thư mục bị xoá cứng");
        assertEquals(parent.getId(), findAsset(live.getId()).getFolderId());
        assertEquals(parent.getId(), findAsset(gone.getId()).getFolderId(), "asset trong thùng rác cũng về cha (FK RESTRICT)");
        assertEquals(1, find(parent.getId()).getItemCount());
        assertEquals(40L, find(parent.getId()).getTotalSizeBytes());

        ReviewFolder withTrashedChild = folder(s, parent, "HasChild");
        trash(folder(s, withTrashedChild, "child"));
        ungroup(s.admin(), withTrashedChild.getId()).andExpect(status().isConflict()).andExpect(code(1323));

        ReviewFolder shared = folder(s, parent, "Shared");
        ShareLink link = shareLinkRepository.save(ShareLink.builder()
                .slug(UUID.randomUUID().toString()).workspaceId(s.workspace().getId()).createdById(s.staff().getId()).build());
        shareLinkItemRepository.save(ShareLinkItem.builder()
                .shareLinkId(link.getId()).folderId(shared.getId()).sortIndex(0).createdAt(LocalDateTime.now()).build());
        ungroup(s.staff(), shared.getId()).andExpect(status().isConflict()).andExpect(code(1324));

        ReviewFolder clash = folder(s, parent, "Clash");
        asset(s, clash, "LIVE.mp4", 1L, false);
        ungroup(s.staff(), clash.getId()).andExpect(status().isConflict()).andExpect(code(1316));
        assertTrue(folderRepository.findById(clash.getId()).isPresent());

        ungroup(s.admin(), root.getId()).andExpect(code(1320));
        ungroup(s.admin(), folder(s, parent, "EditorOwned").getId()).andExpect(status().isOk());
    }

    // ================================================================================ quy ước 4 + ACTIVE

    @Test
    void theTaskFolderIsStillFoundByTaskIdAfterItIsRenamedAndMoved() throws Exception {
        Scene s = scene();
        Task task = taskRepository.save(Task.builder()
                .title("Task_" + UUID.randomUUID()).status(TaskStatusCatalog.REVIEW_A5)
                .workspaceId(s.workspace().getId()).assigneeId(s.editor().getId()).value(BigDecimal.ZERO).build());
        ReviewFolder root = folderPathResolver.ensureRootFolder(s.workspace().getId(), s.editor().getId());
        ReviewFolder taskFolder = folderPathResolver.ensureTaskFolder(root, task.getId(), s.editor().getId());
        // The task's editor opens its folder (tagged with their task) but can't rename it — that's an admin's.
        assertEquals("AUTO", detail(s.editor(), taskFolder.getId()).path("folder").path("origin").asString());
        rename(s.editor(), taskFolder.getId(), Map.of("name", "Mine")).andExpect(status().isForbidden())
                .andExpect(code(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));

        rename(s.staff(), taskFolder.getId(), Map.of("name", "Khách A - bản dựng")).andExpect(status().isOk());
        ReviewFolder archive = folder(s, root, "Archive");
        move(s.staff(), s, archive.getId(), item("FOLDER", taskFolder.getId(), null)).andExpect(status().isOk());
        // Renamed and moved under a folder that isn't theirs: still theirs, still found by its task.
        assertEquals("Khách A - bản dựng", detail(s.editor(), taskFolder.getId()).path("folder").path("name").asString());

        assertEquals(taskFolder.getId(),
                folderPathResolver.ensureTaskFolder(root, task.getId(), s.editor().getId()).getId(),
                "lần upload sau của task vẫn vào đúng thư mục cũ, không đẻ thư mục thứ hai ở gốc");
    }

    @Test
    void writesNeedAnActiveWorkspaceWhileReadsKeepWorking() throws Exception {
        Scene s = scene();
        ReviewFolder root = root(s);
        ReviewFolder a = folder(s, root, "A");
        Workspace workspace = workspaceRepository.findById(s.workspace().getId()).orElseThrow();
        workspace.setStatus(WorkspaceStatus.SUSPENDED);
        workspaceRepository.save(workspace);
        int notActive = ErrorCode.WORKSPACE_NOT_ACTIVE.getCode();

        createFolder(s.staff(), s, null, "New").andExpect(code(notActive));
        rename(s.staff(), a.getId(), Map.of("name", "B")).andExpect(code(notActive));
        move(s.staff(), s, a.getId(), item("FOLDER", folder(s, root, "Z").getId(), null)).andExpect(code(notActive));
        group(s.staff(), s, List.of("x", "y"), "G").andExpect(code(notActive));

        mockMvc.perform(staff(get(TREE + "?workspaceId=" + s.workspace().getId()), s.staff())).andExpect(status().isOk());
        children(s.staff(), a.getId(), "");
    }

    // ================================================================================ editor scope

    /**
     * Editor scope: a MEMBER sees the folders of their own tasks (and everything under them), the folders above only as
     * the way down, and nothing else — another task's folder answers like a missing one, also when they try to make a
     * folder in it. Reorganising (rename, move, group) is refused even inside their own folder.
     */
    @Test
    void anEditorSeesOnlyTheirTaskFolderAndCannotReorganiseIt() throws Exception {
        Scene s = scene();
        ReviewFolder root = root(s);
        Task mine = taskRepository.save(Task.builder()
                .title("Mine_" + UUID.randomUUID()).status(TaskStatusCatalog.IN_PROGRESS)
                .workspaceId(s.workspace().getId()).assigneeId(s.editor().getId()).value(BigDecimal.ZERO).build());
        Task theirs = taskRepository.save(Task.builder()
                .title("Theirs_" + UUID.randomUUID()).status(TaskStatusCatalog.IN_PROGRESS)
                .workspaceId(s.workspace().getId()).assigneeId(s.staff().getId()).value(BigDecimal.ZERO).build());
        ReviewFolder myFolder = folderPathResolver.ensureTaskFolder(root, mine.getId(), s.admin().getId());
        ReviewFolder selects = folder(s, myFolder, "Selects");
        ReviewFolder theirFolder = folderPathResolver.ensureTaskFolder(root, theirs.getId(), s.admin().getId());
        ReviewFolder library = folder(s, root, "Library");
        ReviewAsset myClip = asset(s, selects, "mine.mp4", 10L, true);
        ReviewAsset theirClip = asset(s, theirFolder, "theirs.mp4", 10L, true);

        // Tree: the root (the way down), their task folder and what's under it — nothing else.
        JsonNode tree = dataOf(mockMvc.perform(staff(get(TREE + "?workspaceId=" + s.workspace().getId()), s.editor()))
                .andExpect(status().isOk()).andReturn());
        List<String> visible = ids(tree.path("folders"), "id");
        assertTrue(visible.containsAll(List.of(root.getId(), myFolder.getId(), selects.getId())), visible.toString());
        assertFalse(visible.contains(theirFolder.getId()));
        assertFalse(visible.contains(library.getId()));

        // Listing the root shows only the way to their folder; their folder lists its content.
        assertEquals(List.of(myFolder.getId()), ids(children(s.editor(), "root", "?workspaceId=" + s.workspace().getId())
                .path("folders"), "id"));
        assertEquals(List.of(myClip.getId()), ids(children(s.editor(), selects.getId(), "").path("assets"), "id"));

        // Another task's folder, a library folder and their contents answer like folders that don't exist.
        mockMvc.perform(staff(get(FOLDERS + "/" + theirFolder.getId()), s.editor()))
                .andExpect(status().isNotFound()).andExpect(code(1314));
        mockMvc.perform(staff(get(FOLDERS + "/" + library.getId() + "/children"), s.editor()))
                .andExpect(status().isNotFound()).andExpect(code(1314));

        // No folder of their own making outside their scope: another task's folder is "not found".
        createFolder(s.editor(), s, theirFolder.getId(), "New").andExpect(status().isNotFound()).andExpect(code(1314));
        // Reorganising is an admin's, even inside their own folder.
        int denied = ErrorCode.WORKSPACE_ACCESS_DENIED.getCode();
        rename(s.editor(), selects.getId(), Map.of("name", "Picks")).andExpect(status().isForbidden()).andExpect(code(denied));
        move(s.editor(), s, myFolder.getId(), item("ASSET", myClip.getId(), null))
                .andExpect(status().isForbidden()).andExpect(code(denied));
        ReviewAsset myOtherClip = asset(s, selects, "mine2.mp4", 10L, true);
        group(s.editor(), s, List.of(myClip.getId(), myOtherClip.getId()), "G")
                .andExpect(status().isForbidden()).andExpect(code(denied));
        assertEquals(selects.getId(), findAsset(myClip.getId()).getFolderId(), "nothing moved");
        assertEquals("Selects", find(selects.getId()).getName(), "nothing renamed");
        assertEquals(theirFolder.getId(), findAsset(theirClip.getId()).getFolderId());
    }

    @Test
    void aProjectInTheTrashTakesItsFoldersAndItsTasksFoldersOutOfTheExplorerUntilRestored() throws Exception {
        Scene s = scene();
        ReviewFolder root = root(s);
        Client gone = newClient(s, "Gone");
        Client kept = newClient(s, "Kept");
        ReviewFolder goneFolder = clientFolder(s, root, "Gone", gone);
        ReviewFolder goneSub = folder(s, goneFolder, "Selects");
        ReviewFolder keptFolder = clientFolder(s, root, "Kept", kept);
        ReviewAsset goneClip = asset(s, goneSub, "gone.mp4", 10L, true);
        Task goneTask = taskRepository.save(Task.builder()
                .title("GoneTask_" + UUID.randomUUID()).status(TaskStatusCatalog.IN_PROGRESS)
                .workspaceId(s.workspace().getId()).clientId(gone.getId()).assigneeId(s.editor().getId())
                .value(BigDecimal.ZERO).build());
        ReviewFolder goneTaskFolder = folderPathResolver.ensureTaskFolder(root, goneTask.getId(), s.admin().getId());
        String ws = "?workspaceId=" + s.workspace().getId();

        // Live: everything shows, for the admin and for the editor whose task it is.
        List<String> before = treeIds(s.staff(), s);
        assertTrue(before.containsAll(List.of(goneFolder.getId(), goneSub.getId(), goneTaskFolder.getId(), keptFolder.getId())));
        assertTrue(treeIds(s.editor(), s).contains(goneTaskFolder.getId()));

        gone.setStatus("SOFT_DELETED");
        gone.setDeletedAt(LocalDateTime.now());
        gone.setHardDeleteAfter(LocalDateTime.now().plusDays(30));
        clientRepository.save(gone);

        // In the Trash: the project's folder, what's under it and its tasks' folders are gone; the others stay.
        List<String> hidden = treeIds(s.staff(), s);
        assertFalse(hidden.contains(goneFolder.getId()));
        assertFalse(hidden.contains(goneSub.getId()));
        assertFalse(hidden.contains(goneTaskFolder.getId()));
        assertTrue(hidden.contains(keptFolder.getId()));
        JsonNode listing = children(s.staff(), "root", ws);
        List<String> shown = ids(listing.path("folders"), "id");
        assertFalse(shown.contains(goneFolder.getId()));
        assertFalse(shown.contains(goneTaskFolder.getId()));
        assertTrue(shown.contains(keptFolder.getId()));
        assertEquals(shown.size(), listing.path("summary").path("folderCount").asLong(), "the count matches what is listed");
        mockMvc.perform(staff(get(FOLDERS + "/" + goneSub.getId() + "/children"), s.staff()))
                .andExpect(status().isNotFound()).andExpect(code(1314));
        List<String> editorTree = treeIds(s.editor(), s);
        assertFalse(editorTree.contains(goneTaskFolder.getId()));
        assertFalse(editorTree.contains(goneFolder.getId()));

        // Nothing was deleted: restoring the project brings every folder and file back.
        gone.setStatus("ACTIVE");
        gone.setDeletedAt(null);
        gone.setHardDeleteAfter(null);
        clientRepository.save(gone);
        assertTrue(treeIds(s.staff(), s).containsAll(List.of(goneFolder.getId(), goneSub.getId(), goneTaskFolder.getId())));
        assertEquals(List.of(goneClip.getId()), ids(children(s.staff(), goneSub.getId(), "").path("assets"), "id"));
        assertTrue(treeIds(s.editor(), s).contains(goneTaskFolder.getId()));
    }

    // ================================================================================ helpers

    private List<String> treeIds(User viewer, Scene s) throws Exception {
        JsonNode tree = dataOf(mockMvc.perform(staff(get(TREE + "?workspaceId=" + s.workspace().getId()), viewer))
                .andExpect(status().isOk()).andReturn());
        return ids(tree.path("folders"), "id");
    }

    private Client newClient(Scene s, String name) {
        return clientRepository.save(Client.builder().name(name + "_" + UUID.randomUUID().toString().substring(0, 6))
                .profileId(s.workspace().getProfileId()).status("ACTIVE").tier(ClientTier.standard)
                .inputQuality(3).paymentRating(3).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    /** A project's own folder: tagged with the project, under the root. */
    private ReviewFolder clientFolder(Scene s, ReviewFolder parent, String name, Client client) {
        ReviewFolder created = folder(s, parent, name);
        created.setClientId(String.valueOf(client.getId()));
        return folderRepository.save(created);
    }

    /**
     * Editor scope: an editor only makes folders inside their own task/project folders, and every reorganising write
     * (rename, move, group, ungroup...) is admin-only, so {@code staff} — whoever does the explorer work in these tests,
     * mostly on untagged folders — is a second workspace ADMIN, distinct from {@code admin} (the owner of the root).
     * {@code editor} is a real MEMBER, for the scoped view.
     */
    private record Scene(Workspace workspace, User admin, User staff, User editor) {
    }

    private Scene scene() {
        Workspace workspace = newWorkspace();
        User admin = newUser("admin");
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        User staff = newUser("staff");
        addMember(workspace, staff, WorkspaceRole.ADMIN);
        User editor = newUser("editor");
        addMember(workspace, editor, WorkspaceRole.MEMBER);
        return new Scene(workspace, admin, staff, editor);
    }

    private ReviewFolder root(Scene s) {
        return folderPathResolver.ensureRootFolder(s.workspace().getId(), s.admin().getId());
    }

    private ReviewFolder folder(Scene s, ReviewFolder parent, String name) {
        return folderAt(s, parent, name, parent.getDepth() + 1, s.staff());
    }

    private ReviewFolder folderAt(Scene s, ReviewFolder parent, String name, int depth, User creator) {
        String path = parent.getPath().endsWith("/") ? parent.getPath() + name : parent.getPath() + "/" + name;
        return folderRepository.save(ReviewFolder.builder()
                .workspaceId(s.workspace().getId()).parentId(parent.getId()).name(name)
                .path(path).depth(depth).createdById(creator.getId()).build());
    }

    private ReviewAsset asset(Scene s, ReviewFolder folder, String name, long sizeBytes, boolean ready) {
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(s.workspace().getId())
                .name(name).mediaKind(ReviewMediaKind.VIDEO).createdById(s.staff().getId()).build());
        ReviewVersion version = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(1).workspaceId(s.workspace().getId())
                .fileName(name).mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4").sizeBytes(sizeBytes)
                .pipelineStatus(ready ? ReviewPipelineStatus.READY : ReviewPipelineStatus.PROCESSING)
                .reviewState(ReviewState.AWAITING_REVIEW)
                .muxPlaybackId(ready ? "pb_" + UUID.randomUUID() : null)
                .uploaderId(s.staff().getId()).build());
        assetRepository.setCurrentVersion(asset.getId(), version.getId());
        return findAsset(asset.getId());
    }

    private void trash(ReviewFolder folder) {
        ReviewFolder fresh = find(folder.getId());
        fresh.setDeletedAt(LocalDateTime.now());
        folderRepository.save(fresh);
    }

    private void trashAsset(ReviewAsset asset) {
        ReviewAsset fresh = findAsset(asset.getId());
        fresh.setDeletedAt(LocalDateTime.now());
        assetRepository.save(fresh);
    }

    private ReviewFolder find(String id) {
        return folderRepository.findById(id).orElseThrow();
    }

    private ReviewAsset findAsset(String id) {
        return assetRepository.findById(id).orElseThrow();
    }

    private ResultActions createFolder(User caller, Scene s, String parentId, String name) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("workspaceId", s.workspace().getId());
        body.put("parentId", parentId);
        body.put("name", name);
        return mockMvc.perform(staffJson(post(FOLDERS), caller, body));
    }

    private ResultActions rename(User caller, String folderId, Map<String, Object> body) throws Exception {
        return mockMvc.perform(staffJson(patch(FOLDERS + "/" + folderId), caller, body));
    }

    private ResultActions ungroup(User caller, String folderId) throws Exception {
        return mockMvc.perform(staff(post(FOLDERS + "/" + folderId + "/ungroup"), caller));
    }

    private ResultActions group(User caller, Scene s, List<String> assetIds, String name) throws Exception {
        return mockMvc.perform(staffJson(post(GROUP), caller,
                Map.of("workspaceId", s.workspace().getId(), "assetIds", assetIds, "name", name)));
    }

    @SafeVarargs
    private ResultActions move(User caller, Scene s, String targetFolderId, Map<String, Object>... items) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("workspaceId", s.workspace().getId());
        body.put("targetFolderId", targetFolderId);
        body.put("items", List.of(items));
        return mockMvc.perform(staffJson(post(MOVE), caller, body));
    }

    private static Map<String, Object> item(String type, String id, Integer expectedRowVersion) {
        Map<String, Object> item = new HashMap<>();
        item.put("type", type);
        item.put("id", id);
        item.put("expectedRowVersion", expectedRowVersion);
        return item;
    }

    private JsonNode detail(User caller, String folderId) throws Exception {
        return dataOf(mockMvc.perform(staff(get(FOLDERS + "/" + folderId), caller)).andExpect(status().isOk()).andReturn());
    }

    private JsonNode children(User caller, String folderId, String query) throws Exception {
        return dataOf(mockMvc.perform(staff(get(FOLDERS + "/" + folderId + "/children" + query), caller))
                .andExpect(status().isOk()).andReturn());
    }

    private String idOf(ResultActions created) throws Exception {
        return dataOf(created.andExpect(status().isCreated()).andReturn()).path("id").asString();
    }

    private static int rowVersionIn(JsonNode moveData, String id) {
        for (JsonNode n : moveData.path("moved")) {
            if (id.equals(n.path("id").asString())) {
                return n.path("rowVersion").asInt();
            }
        }
        throw new AssertionError("không có " + id + " trong moved");
    }

    private static List<String> ids(JsonNode array, String field) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.path(field).asString()));
        return out;
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    private static boolean absent(JsonNode node) {
        return node.isMissingNode() || node.isNull();
    }

    private static ResultMatcher code(int code) {
        return jsonPath("$.code").value(code);
    }

    private MockHttpServletRequestBuilder staff(MockHttpServletRequestBuilder builder, User user) {
        return builder.with(csrf()).header("Authorization", "Bearer "
                + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion()));
    }

    private MockHttpServletRequestBuilder staffJson(MockHttpServletRequestBuilder builder, User user, Map<String, Object> body) {
        return staff(builder, user).contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
    }

    private JsonNode dataOf(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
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
