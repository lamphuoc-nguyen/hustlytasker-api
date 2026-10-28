package xyz.hustlytasker.review.service.impl;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.review.dto.response.ReviewFolderManifestResponse;
import xyz.hustlytasker.review.dto.request.CopyReviewItemsRequest;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.request.CreateReviewFolderBatchRequest;
import xyz.hustlytasker.review.dto.request.CreateReviewFolderRequest;
import xyz.hustlytasker.review.dto.request.EnsureProjectFolderRequest;
import xyz.hustlytasker.review.dto.request.GroupReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.MoveReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.RenameReviewAssetRequest;
import xyz.hustlytasker.review.dto.request.RenameReviewFolderRequest;
import xyz.hustlytasker.review.dto.request.StackReviewAssetsRequest;
import xyz.hustlytasker.review.dto.response.ReviewAssetVersionsResponse;
import xyz.hustlytasker.review.event.ReviewVersionReadyEvent;
import xyz.hustlytasker.review.util.ReviewAssetHeadPointer;
import xyz.hustlytasker.review.dto.response.SignedUrlResponse;
import xyz.hustlytasker.review.storage.R2Storage;
import xyz.hustlytasker.review.dto.request.ReviewChildrenSort;
import xyz.hustlytasker.review.dto.request.ReviewTrashItemType;
import xyz.hustlytasker.review.dto.response.ReviewExplorerAssetResponse;
import xyz.hustlytasker.review.dto.response.ReviewExplorerMutationResponses;
import xyz.hustlytasker.review.dto.response.ReviewFolderChildrenResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderDetailResponse;
import xyz.hustlytasker.review.dto.response.ReviewFolderResponse;
import xyz.hustlytasker.review.dto.response.ReviewTreeResponse;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.media.MuxPlaybackTokenIssuer;
import xyz.hustlytasker.review.repository.ReviewAssetChildrenQuery;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.service.ReviewExplorerService;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.review.util.ReviewChildrenCursor;
import xyz.hustlytasker.review.util.ReviewFolderPathResolver;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * RV Giai đoạn G — xem javadoc {@link ReviewExplorerService} và đầu mục G của checklist (9 quy ước Java-first).
 *
 * <p><b>Thứ tự guard của mọi đường ghi:</b> IDOR (thành viên / id thuộc workspace) → quyền → workspace ACTIVE + khoá ghi theo
 * gói → khoá cây → ĐỌC LẠI dưới khoá → kiểm nghiệp vụ (tên, độ sâu, chu trình) → ghi. Kiểm xong mới ghi: một lỗi nghiệp vụ ở
 * item thứ 50 của mẻ di chuyển không để lại 49 item đã dời (transaction rollback cũng lo được, nhưng CAS thua thì không có gì để
 * đoán — kiểm trước làm lỗi nghiệp vụ tất định).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewExplorerServiceImpl implements ReviewExplorerService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    static final int MAX_DEPTH = 20;
    static final int NAME_MAX = 255;
    static final int TREE_CAP = 2000;
    static final int DEFAULT_PAGE_SIZE = 60;
    static final int MAX_PAGE_SIZE = 200;
    static final int PREVIEW_FOLDER_CAP = 60;
    static final int MAX_NAME_SUFFIX = 999;
    /** H2 folders/batch — trần số đường dẫn (sau khi thêm tiền tố và khử trùng), khuôn hệ cũ. */
    static final int BATCH_PATH_CAP = 250;
    /** H6 copy — trần thư mục + asset mới trong một lượt (một transaction dưới khoá cây). */
    static final int COPY_ROW_CAP = 500;
    /** H7 manifest — trần số tệp (Q-RV-17); vượt ⇒ 1335, không cắt. */
    static final int MANIFEST_FILE_CAP = 1000;
    /** Phanh cho dữ liệu hỏng có chu trình {@code parentId} — cùng trần BFS của P6 E1; chạm trần là ném, không cắt im lặng. */
    private static final int MAX_WALK = 100;
    private static final String TREE_LOCK_PREFIX = "review:tree:";
    static final String ROOT_ALIAS = "root";

    private final ReviewFolderRepository folderRepository;
    private final ReviewAssetRepository assetRepository;
    private final ReviewVersionRepository versionRepository;
    private final ShareLinkItemRepository shareLinkItemRepository;
    private final ReviewAssetChildrenQuery childrenQuery;
    private final ReviewFolderPathResolver folderPathResolver;
    private final ReviewAccessGuard accessGuard;
    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final EntitlementsService entitlementsService;
    private final MuxPlaybackTokenIssuer tokenIssuer;
    private final R2Storage r2Storage;
    /** H5 — đọc lại hàng DƯỚI khoá ({@code refresh}), xem {@code lockLiveAsset}. */
    private final EntityManager entityManager;
    /** H5 — luật head chung (quy ước 2 của H). */
    private final ReviewAssetHeadPointer headPointer;
    /** H5 gộp — head đích tiến lên ⇒ bridge {@code Q-RV-20}. */
    private final ApplicationEventPublisher eventPublisher;
    /** H6 copy — Q-RV-21: bản copy cộng hạn mức theo từng hàng version. */
    private final QuotaService quotaService;
    /** H7 manifest — 12 lượt / 10 phút theo người gọi + workspace. */
    private final RateLimitService rateLimitService;
    private final Clock clock;
    // Editors (workspace MEMBER) read the folders of their own projects and tasks; every write here is admin-only.
    private final xyz.hustlytasker.review.util.EditorFileScope editorFileScope;
    // Folders of a project in the Trash stay out of the tree and the listings until the project is restored.
    private final xyz.hustlytasker.review.util.TrashedProjectFolders trashedProjectFolders;
    // Spec v2 R5 / V7: a stacked-in head the client has not seen kills the links that would show it, in this transaction.
    private final xyz.hustlytasker.review.util.ClientLinkRevoker clientLinkRevoker;

    /** H3 download-url — cùng 900s của view-url / guest download-url. */
    static final Duration DOWNLOAD_URL_TTL = Duration.ofSeconds(900);

    // ================================================================================ G2 · cây

    @Override
    @Transactional(readOnly = true)
    public ReviewTreeResponse getTree(String callerUserId, String workspaceId) {
        // AF A3 allowlist (Q-AF-7 = (b)): duyệt cây để tìm file mà tải về khi gói LOCKED — IgnoringLock. Mọi đường ghi của
        // explorer vẫn qua assertWriteAllowed nên LOCKED không ghi được gì.
        workspaceAccessService.verifyAccessIgnoringLock(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        List<ReviewFolder> rows = folderRepository.findByWorkspaceIdAndDeletedAtIsNullOrderByNameAsc(
                workspaceId, Limit.of(TREE_CAP + 1));
        if (rows.size() > TREE_CAP) {
            throw new AppException(ErrorCode.REVIEW_TREE_TOO_LARGE);
        }
        rows = trashedProjectFolders.visible(rows);
        // Editor scope: an editor's tree is the way down to their projects' and tasks' folders.
        Optional<xyz.hustlytasker.review.util.EditorFileScope.Scope> scope = editorFileScope.of(callerUserId, workspaceId);
        if (scope.isPresent()) {
            rows = rows.stream().filter(scope.get()::canNavigate).toList();
        }
        Set<String> parents = new HashSet<>();
        rows.forEach(f -> {
            if (f.getParentId() != null) {
                parents.add(f.getParentId());
            }
        });
        return ReviewTreeResponse.builder()
                .folders(rows.stream()
                        .map(f -> ReviewTreeResponse.Node.builder()
                                .id(f.getId()).parentId(f.getParentId()).name(f.getName())
                                .hasChildren(parents.contains(f.getId()))
                                .writable(scope.map(sc -> sc.canOpen(f)).orElse(true)).build())
                        .toList())
                .build();
    }

    // ================================================================================ G3 · tạo / chi tiết / đổi tên

    @Override
    @Transactional
    public ReviewFolderResponse createFolder(String callerUserId, CreateReviewFolderRequest request) {
        Workspace workspace = accessGuard.requireActiveWorkspaceAccess(callerUserId, request.getWorkspaceId(), WorkspaceRole.MEMBER);
        // Editors add folders only inside the ones they can open (their tasks' and projects'), never at the root.
        Optional<xyz.hustlytasker.review.util.EditorFileScope.Scope> scope = editorFileScope.of(callerUserId, workspace.getId());
        if (scope.isPresent() && isBlank(request.getParentId())) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        String name = normalizeName(request.getName());
        String workspaceId = workspace.getId();

        // Gốc tạo trong transaction riêng (ReviewFolderWriter) nên dựng TRƯỚC khoá — cùng thứ tự hệ cũ "ensure root ngoài tx".
        String parentId = isBlank(request.getParentId())
                ? folderPathResolver.ensureRootFolder(workspaceId, callerUserId).getId()
                : request.getParentId();
        lockTree(workspaceId);
        ReviewFolder parent = requireLiveFolder(workspaceId, parentId);
        editorFileScope.requireOpen(scope, parent);
        if (parent.getDepth() + 1 > MAX_DEPTH) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_MAX_DEPTH);
        }
        String uniqueName = uniqueName(name, liveChildFolderNames(workspaceId, parent.getId(), null));
        ReviewFolder created = insertFolder(ReviewFolder.builder()
                .workspaceId(workspaceId)
                .parentId(parent.getId())
                .name(uniqueName)
                .path(childPath(parent.getPath(), uniqueName))
                .depth(parent.getDepth() + 1)
                .createdById(callerUserId)
                .build());

        AUDIT_LOG.info("event=REVIEW_FOLDER_CREATED userId={} workspaceId={} folderId={} parentId={}",
                callerUserId, workspaceId, created.getId(), parent.getId());
        return toFolderResponses(workspaceId, List.of(created), false).get(0);
    }

    @Override
    @Transactional
    public ReviewFolderResponse ensureProjectFolder(String callerUserId, EnsureProjectFolderRequest request) {
        Workspace workspace = accessGuard.requireActiveWorkspaceAccess(callerUserId, request.getWorkspaceId(), WorkspaceRole.MEMBER);
        // Editor scope: the project page's "Raw files & Assets" opens this folder for an editor too, but only for a
        // project they have a task in — the same "not found" as an unknown folder otherwise.
        Optional<xyz.hustlytasker.review.util.EditorFileScope.Scope> scope =
                editorFileScope.of(callerUserId, workspace.getId());
        if (scope.isPresent() && !scope.get().hasProject(request.getClientId())) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        // Client names may contain "/", folder names can't.
        String name = normalizeName(request.getName() == null ? null : request.getName().replace('/', '-'));
        String workspaceId = workspace.getId();

        ReviewFolder root = folderPathResolver.ensureRootFolder(workspaceId, callerUserId);
        ReviewFolder folder = folderPathResolver.ensureProjectFolder(
                root, String.valueOf(request.getClientId()), name, callerUserId);

        AUDIT_LOG.info("event=REVIEW_PROJECT_FOLDER_ENSURED userId={} workspaceId={} folderId={} clientId={}",
                callerUserId, workspaceId, folder.getId(), request.getClientId());
        return toFolderResponses(workspaceId, List.of(folder), false).get(0);
    }

    @Override
    @Transactional(readOnly = true)
    public ReviewFolderDetailResponse getFolder(String callerUserId, String folderId) {
        ReviewFolder folder = loadLiveFolderForMember(callerUserId, folderId);
        editorFileScope.requireNavigable(editorFileScope.of(callerUserId, folder.getWorkspaceId()), folder);
        FolderLookup lookup = new FolderLookup(folder.getWorkspaceId(), List.of(folder));
        List<ReviewFolderDetailResponse.Crumb> crumbs = new ArrayList<>();
        String current = folder.getParentId();
        int steps = 0;
        while (current != null) {
            guardWalk(++steps, folder.getWorkspaceId());
            Optional<ReviewFolder> ancestor = lookup.get(current);
            if (ancestor.isEmpty()) {
                break;
            }
            ReviewFolder a = ancestor.get();
            crumbs.add(ReviewFolderDetailResponse.Crumb.builder()
                    .id(a.getId()).name(a.getName()).deleted(a.getDeletedAt() != null).build());
            current = a.getParentId();
        }
        Collections.reverse(crumbs);
        return ReviewFolderDetailResponse.builder()
                .folder(toFolderResponses(folder.getWorkspaceId(), List.of(folder), false).get(0))
                .breadcrumb(crumbs)
                .build();
    }

    @Override
    @Transactional
    public ReviewFolderResponse renameFolder(String callerUserId, String folderId, RenameReviewFolderRequest request) {
        ReviewFolder loaded = loadLiveFolderForMember(callerUserId, folderId);
        String workspaceId = loaded.getWorkspaceId();
        Workspace workspace = accessGuard.requireActiveWorkspace(workspaceId);
        editorFileScope.requireWriter(callerUserId, workspaceId); // editors read the explorer, never write it
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        if (isSystem(loaded)) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_SYSTEM);
        }
        String name = normalizeName(request.getName());

        lockTree(workspaceId);
        ReviewFolder folder = requireLiveFolder(workspaceId, folderId);
        if (name.equals(folder.getName())) {
            // Không đổi thì không ghi, không bump — cùng bất biến C3/F5.
            return toFolderResponses(workspaceId, List.of(folder), false).get(0);
        }
        if (liveChildFolderNames(workspaceId, folder.getParentId(), folder.getId()).contains(lower(name))) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
        }
        ReviewFolder parent = requireLiveFolder(workspaceId, folder.getParentId());
        String newPath = childPath(parent.getPath(), name);
        // Một cơ chế cho 1317: điều kiện rowVersion nằm TRONG câu UPDATE (bản client đưa lên, không thì bản vừa đọc dưới khoá).
        int expected = request.getExpectedRowVersion() != null ? request.getExpectedRowVersion() : folder.getRowVersion();
        int updated;
        try {
            updated = folderRepository.casRename(workspaceId, folderId, expected, name, newPath, LocalDateTime.now(clock));
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
        }
        if (updated == 0) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_ROW_VERSION_MISMATCH);
        }
        rewriteSubtreePaths(workspaceId, folderId, newPath, folder.getDepth());

        AUDIT_LOG.info("event=REVIEW_FOLDER_RENAMED userId={} workspaceId={} folderId={}", callerUserId, workspaceId, folderId);
        return toFolderResponses(workspaceId, List.of(requireLiveFolder(workspaceId, folderId)), false).get(0);
    }

    // ================================================================================ G4 · danh sách con

    @Override
    @Transactional(readOnly = true)
    public ReviewFolderChildrenResponse getChildren(String callerUserId, String folderId, String workspaceId,
                                                    String sortParam, String dirParam, String cursor, int limit) {
        ReviewFolder container;
        if (ROOT_ALIAS.equals(folderId)) {
            if (isBlank(workspaceId)) {
                throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
            }
            // Vào theo workspaceId ⇒ lỗi của tầng workspace (ReviewAccessGuard tầng 1), không phải 1314.
            workspaceAccessService.verifyAccessIgnoringLock(callerUserId, workspaceId, WorkspaceRole.MEMBER); // AF A3 allowlist (b)
            container = folderRepository.findBySystemKey(ReviewFolderPathResolver.rootSystemKey(workspaceId))
                    .filter(f -> f.getDeletedAt() == null)
                    .orElse(null);
            if (container == null) {
                // Đường đọc không tạo gốc: workspace chưa từng upload thì cây rỗng.
                return ReviewFolderChildrenResponse.builder()
                        .folders(List.of()).assets(List.of())
                        .summary(ReviewFolderChildrenResponse.Summary.builder().build())
                        .build();
            }
        } else {
            container = loadLiveFolderForMember(callerUserId, folderId);
        }
        String ws = container.getWorkspaceId();
        // A project in the Trash: its folders (and its tasks' folders) are not listed, and opening one reads as missing.
        Set<String> hiddenFolders = trashedProjectFolders.hiddenIds(
                folderRepository.findByWorkspaceIdAndDeletedAtIsNullOrderByNameAsc(ws, Limit.of(TREE_CAP + 1)));
        if (hiddenFolders.contains(container.getId())) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
        // Editor scope: an editor lists a folder on the way down to theirs (seeing only that way) or one of theirs
        // (seeing all of it). `partial` = a folder above theirs, whose other children stay hidden.
        Optional<xyz.hustlytasker.review.util.EditorFileScope.Scope> scope = editorFileScope.of(callerUserId, ws);
        if (!ROOT_ALIAS.equals(folderId)) {
            editorFileScope.requireNavigable(scope, container);
        }
        boolean partial = scope.isPresent() && !scope.get().canOpen(container);
        ReviewChildrenSort sort = ReviewChildrenSort.fromParam(sortParam);
        boolean ascending = "asc".equals(dirParam);
        int pageSize = limit <= 0 ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);
        ReviewChildrenCursor.Position after = isBlank(cursor) ? null : ReviewChildrenCursor.decode(cursor, sort, ascending);

        List<ReviewFolderResponse> folders = List.of();
        if (after == null) {
            List<ReviewFolder> children = new ArrayList<>(
                    folderRepository.findByWorkspaceIdAndParentIdAndDeletedAtIsNullOrderByNameAsc(ws, container.getId()));
            if (sort == ReviewChildrenSort.NAME && !ascending) {
                Collections.reverse(children);
            }
            children.removeIf(child -> hiddenFolders.contains(child.getId()));
            if (partial) {
                children.removeIf(child -> !scope.get().canNavigate(child));
            }
            folders = toFolderResponses(ws, children, true);
        }

        List<ReviewAssetChildrenQuery.Row> rows = childrenQuery.page(ws, container.getId(), sort, ascending, after, pageSize + 1);
        boolean hasMore = rows.size() > pageSize;
        List<ReviewAssetChildrenQuery.Row> page = hasMore ? rows.subList(0, pageSize) : rows;
        String nextCursor = null;
        if (hasMore && !page.isEmpty()) {
            ReviewAssetChildrenQuery.Row last = page.get(page.size() - 1);
            nextCursor = ReviewChildrenCursor.encode(sort, ascending, last.sortValue(), last.asset().getId());
        }
        if (partial) {
            // Only an editor's own task files show in a folder above theirs. The cursor still walks the full list, so
            // a page can come back short — never with someone else's file.
            page = page.stream().filter(row -> scope.get().canSee(row.asset())).toList();
        }

        List<String> containerIds = List.of(container.getId());
        if (partial) {
            // The folder's real totals would count what this editor can't see — give them what they can.
            return ReviewFolderChildrenResponse.builder()
                    .folders(folders)
                    .assets(toAssetResponses(ws, page))
                    .summary(ReviewFolderChildrenResponse.Summary.builder()
                            .folderCount((long) folders.size())
                            .assetCount((long) page.size())
                            .totalBytes(0L)
                            .build())
                    .nextCursor(nextCursor)
                    .build();
        }
        return ReviewFolderChildrenResponse.builder()
                .folders(folders)
                .assets(toAssetResponses(ws, page))
                .summary(ReviewFolderChildrenResponse.Summary.builder()
                        .folderCount(hiddenFolders.isEmpty()
                                ? countMap(folderRepository.countLiveChildrenByParent(ws, containerIds))
                                        .getOrDefault(container.getId(), 0L)
                                : folderRepository.findByWorkspaceIdAndParentIdAndDeletedAtIsNullOrderByNameAsc(ws, container.getId())
                                        .stream().filter(f -> !hiddenFolders.contains(f.getId())).count())
                        .assetCount(assetRepository.countByWorkspaceIdAndFolderIdAndDeletedAtIsNull(ws, container.getId()))
                        .totalBytes(countMap(folderRepository.sumLiveSubtreeBytes(ws, containerIds))
                                .getOrDefault(container.getId(), 0L))
                        .build())
                .nextCursor(nextCursor)
                .build();
    }

    // ================================================================================ G8 · di chuyển

    @Override
    @Transactional
    public ReviewExplorerMutationResponses.Move moveItems(String callerUserId, MoveReviewItemsRequest request) {
        Workspace workspace = accessGuard.requireActiveWorkspaceAccess(callerUserId, request.getWorkspaceId(), WorkspaceRole.MEMBER);
        editorFileScope.requireWriter(callerUserId, workspace.getId()); // editors read the explorer, never write it
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        String workspaceId = workspace.getId();
        String targetId = isBlank(request.getTargetFolderId())
                ? folderPathResolver.ensureRootFolder(workspaceId, callerUserId).getId()
                : request.getTargetFolderId();

        lockTree(workspaceId);
        ReviewFolder target = requireLiveFolder(workspaceId, targetId);

        // Khử trùng theo (type, id); lần xuất hiện đầu giữ expectedRowVersion của nó.
        Map<String, Integer> expectedFolders = new LinkedHashMap<>();
        Map<String, Integer> expectedAssets = new LinkedHashMap<>();
        for (MoveReviewItemsRequest.Item item : request.getItems()) {
            Map<String, Integer> bucket = item.getType() == ReviewTrashItemType.FOLDER ? expectedFolders : expectedAssets;
            if (!bucket.containsKey(item.getId())) {
                bucket.put(item.getId(), item.getExpectedRowVersion());
            }
        }
        List<ReviewFolder> folders = expectedFolders.isEmpty() ? List.of()
                : folderRepository.findByWorkspaceIdAndIdIn(workspaceId, expectedFolders.keySet()).stream()
                        .filter(f -> f.getDeletedAt() == null).toList();
        List<ReviewAsset> assets = expectedAssets.isEmpty() ? List.of()
                : assetRepository.findByWorkspaceIdAndIdIn(workspaceId, expectedAssets.keySet()).stream()
                        .filter(a -> a.getDeletedAt() == null).toList();
        if (folders.size() != expectedFolders.size() || assets.size() != expectedAssets.size()) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
        if (folders.stream().anyMatch(ReviewExplorerServiceImpl::isSystem)) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_SYSTEM);
        }

        List<ReviewFolder> lookupSeed = new ArrayList<>(folders);
        lookupSeed.add(target);
        FolderLookup lookup = new FolderLookup(workspaceId, lookupSeed);
        Set<String> selectedFolderIds = expectedFolders.keySet();
        List<ReviewExplorerMutationResponses.Moved> moved = new ArrayList<>();

        // ── Kiểm toàn mẻ trước khi ghi ─────────────────────────────────────────────────────────────
        List<ReviewFolder> foldersToMove = new ArrayList<>();
        for (ReviewFolder folder : folders) {
            boolean travelsWithSelectedAncestor = folder.getParentId() != null
                    && lookup.chainHitsAny(folder.getParentId(), selectedFolderIds);
            if (travelsWithSelectedAncestor || target.getId().equals(folder.getParentId())) {
                moved.add(moved(ReviewTrashItemType.FOLDER, folder.getId(), folder.getRowVersion()));
                continue;
            }
            if (lookup.chainHitsAny(target.getId(), Set.of(folder.getId()))) {
                throw new AppException(ErrorCode.REVIEW_FOLDER_CYCLE);
            }
            if (target.getDepth() + 1 + subtreeHeight(workspaceId, folder.getId()) > MAX_DEPTH) {
                throw new AppException(ErrorCode.REVIEW_FOLDER_MAX_DEPTH);
            }
            foldersToMove.add(folder);
        }
        List<ReviewAsset> assetsToMove = new ArrayList<>();
        for (ReviewAsset asset : assets) {
            if (lookup.chainHitsAny(asset.getFolderId(), selectedFolderIds) || target.getId().equals(asset.getFolderId())) {
                moved.add(moved(ReviewTrashItemType.ASSET, asset.getId(), asset.getRowVersion()));
                continue;
            }
            assetsToMove.add(asset);
        }
        // Q-RV-13: di chuyển va tên ⇒ 409 cả mẻ. Thư mục so với thư mục, asset so với asset (hai unique index riêng), và trùng
        // nhau ngay trong mẻ cũng là va.
        if (!foldersToMove.isEmpty()) {
            Set<String> taken = liveChildFolderNames(workspaceId, target.getId(), null);
            for (ReviewFolder folder : foldersToMove) {
                if (!taken.add(lower(folder.getName()))) {
                    throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
                }
            }
        }
        if (!assetsToMove.isEmpty()) {
            Set<String> taken = new HashSet<>(assetRepository.findLiveLowerNamesInFolder(workspaceId, target.getId()));
            for (ReviewAsset asset : assetsToMove) {
                if (!taken.add(lower(asset.getName()))) {
                    throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
                }
            }
        }

        // ── Ghi ────────────────────────────────────────────────────────────────────────────────────
        LocalDateTime now = LocalDateTime.now(clock);
        Map<String, Long> bytesByAsset = liveBytesByAsset(workspaceId, assetsToMove);
        try {
            for (ReviewFolder folder : foldersToMove) {
                int expected = orCurrent(expectedFolders.get(folder.getId()), folder.getRowVersion());
                String path = childPath(target.getPath(), folder.getName());
                int depth = target.getDepth() + 1;
                if (folderRepository.casMove(workspaceId, folder.getId(), expected, target.getId(), path, depth, now) == 0) {
                    throw new AppException(ErrorCode.REVIEW_FOLDER_ROW_VERSION_MISMATCH);
                }
                rewriteSubtreePaths(workspaceId, folder.getId(), path, depth);
                moved.add(moved(ReviewTrashItemType.FOLDER, folder.getId(), expected + 1));
            }
            for (ReviewAsset asset : assetsToMove) {
                int expected = orCurrent(expectedAssets.get(asset.getId()), asset.getRowVersion());
                if (assetRepository.casMove(workspaceId, asset.getId(), expected, target.getId(), now) == 0) {
                    throw new AppException(ErrorCode.REVIEW_FOLDER_ROW_VERSION_MISMATCH);
                }
                long bytes = bytesByAsset.getOrDefault(asset.getId(), 0L);
                folderRepository.addToCounters(asset.getFolderId(), -1, -bytes);
                folderRepository.addToCounters(target.getId(), 1, bytes);
                moved.add(moved(ReviewTrashItemType.ASSET, asset.getId(), expected + 1));
            }
        } catch (DataIntegrityViolationException e) {
            // Người ghi không cầm khoá cây (upload tạo asset trùng tên ở đích) chen giữa lúc kiểm và lúc ghi.
            throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
        }

        AUDIT_LOG.info("event=REVIEW_ITEMS_MOVED userId={} workspaceId={} targetFolderId={} folders={} assets={}",
                callerUserId, workspaceId, target.getId(), foldersToMove.size(), assetsToMove.size());
        return ReviewExplorerMutationResponses.Move.builder().moved(moved).build();
    }

    // ================================================================================ G7 · group / ungroup

    @Override
    @Transactional
    public ReviewExplorerMutationResponses.Group groupItems(String callerUserId, GroupReviewItemsRequest request) {
        Workspace workspace = accessGuard.requireActiveWorkspaceAccess(callerUserId, request.getWorkspaceId(), WorkspaceRole.MEMBER);
        editorFileScope.requireWriter(callerUserId, workspace.getId()); // editors read the explorer, never write it
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        String workspaceId = workspace.getId();
        String name = normalizeName(request.getName());

        lockTree(workspaceId);
        Set<String> assetIds = new LinkedHashSet<>(request.getAssetIds());
        List<ReviewAsset> assets = assetRepository.findByWorkspaceIdAndIdIn(workspaceId, assetIds).stream()
                .filter(a -> a.getDeletedAt() == null).toList();
        if (assets.size() != assetIds.size()) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
        Set<String> sourceFolderIds = new HashSet<>();
        assets.forEach(a -> sourceFolderIds.add(a.getFolderId()));
        if (assets.size() < 2 || sourceFolderIds.size() != 1) {
            throw new AppException(ErrorCode.REVIEW_GROUP_INVALID_SELECTION);
        }
        ReviewFolder parent = requireLiveFolder(workspaceId, sourceFolderIds.iterator().next());
        if (parent.getDepth() + 1 > MAX_DEPTH) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_MAX_DEPTH);
        }
        String uniqueName = uniqueName(name, liveChildFolderNames(workspaceId, parent.getId(), null));
        ReviewFolder created = insertFolder(ReviewFolder.builder()
                .workspaceId(workspaceId)
                .parentId(parent.getId())
                .name(uniqueName)
                .path(childPath(parent.getPath(), uniqueName))
                .depth(parent.getDepth() + 1)
                .createdById(callerUserId)
                .build());

        // Asset đến từ CÙNG một thư mục nên tên của chúng vốn đã khác nhau theo lower(name) — thư mục mới rỗng không va được.
        long bytes = liveBytesByAsset(workspaceId, assets).values().stream().mapToLong(Long::longValue).sum();
        assetRepository.moveLiveToFolder(workspaceId, assetIds, created.getId(), LocalDateTime.now(clock));
        folderRepository.addToCounters(parent.getId(), -assets.size(), -bytes);
        folderRepository.addToCounters(created.getId(), assets.size(), bytes);

        AUDIT_LOG.info("event=REVIEW_ITEMS_GROUPED userId={} workspaceId={} folderId={} assets={}",
                callerUserId, workspaceId, created.getId(), assets.size());
        ReviewFolder reloaded = requireLiveFolder(workspaceId, created.getId());
        return ReviewExplorerMutationResponses.Group.builder()
                .folderId(created.getId())
                .folder(toFolderResponses(workspaceId, List.of(reloaded), false).get(0))
                .build();
    }

    @Override
    @Transactional
    public ReviewExplorerMutationResponses.Ungroup ungroupFolder(String callerUserId, String folderId) {
        ReviewFolder loaded = folderRepository.findByIdAndDeletedAtIsNull(folderId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
        String workspaceId = loaded.getWorkspaceId();
        WorkspaceMember member = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
        // Editor scope (2026-10): the explorer is read-only for editors, so ungrouping is admin-only now — the
        // creator exception predates it.
        if (!TaskAccessGuard.isAdmin(member.getRole())) {
            throw new AppException(ErrorCode.REVIEW_UNGROUP_FORBIDDEN);
        }
        if (isSystem(loaded) || loaded.getParentId() == null) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_SYSTEM);
        }
        Workspace workspace = accessGuard.requireActiveWorkspace(workspaceId);
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        lockTree(workspaceId);
        ReviewFolder folder = requireLiveFolder(workspaceId, folderId);
        if (folderRepository.existsByWorkspaceIdAndParentId(workspaceId, folderId)) {
            throw new AppException(ErrorCode.REVIEW_UNGROUP_HAS_SUBFOLDERS);
        }
        if (shareLinkItemRepository.countByFolderId(folderId) > 0) {
            throw new AppException(ErrorCode.REVIEW_UNGROUP_SHARED);
        }
        ReviewFolder parent = requireLiveFolder(workspaceId, folder.getParentId());
        List<ReviewAsset> liveAssets = assetRepository.findByWorkspaceIdAndFolderIdAndDeletedAtIsNull(workspaceId, folderId);
        Set<String> taken = new HashSet<>(assetRepository.findLiveLowerNamesInFolder(workspaceId, parent.getId()));
        for (ReviewAsset asset : liveAssets) {
            if (!taken.add(lower(asset.getName()))) {
                throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
            }
        }

        long bytes = liveBytesByAsset(workspaceId, liveAssets).values().stream().mapToLong(Long::longValue).sum();
        try {
            assetRepository.moveAllOutOfFolder(workspaceId, folderId, parent.getId(), LocalDateTime.now(clock));
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
        }
        if (!liveAssets.isEmpty()) {
            folderRepository.addToCounters(parent.getId(), liveAssets.size(), bytes);
        }
        folderRepository.hardDeleteEmpty(workspaceId, folderId);

        AUDIT_LOG.info("event=REVIEW_FOLDER_UNGROUPED userId={} workspaceId={} folderId={} parentId={} assets={}",
                callerUserId, workspaceId, folderId, parent.getId(), liveAssets.size());
        return ReviewExplorerMutationResponses.Ungroup.builder()
                .movedAssetIds(liveAssets.stream().map(ReviewAsset::getId).toList())
                .parentId(parent.getId())
                .build();
    }

    // ================================================================================ H3 · asset: đổi tên, version, tải

    @Override
    @Transactional
    public ReviewExplorerAssetResponse renameAsset(String callerUserId, String assetId, RenameReviewAssetRequest request) {
        ReviewAsset loaded = loadLiveAssetForMember(callerUserId, assetId);
        String workspaceId = loaded.getWorkspaceId();
        Workspace workspace = accessGuard.requireActiveWorkspace(workspaceId);
        editorFileScope.requireWriter(callerUserId, workspaceId); // editors read the explorer, never write it
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        String name = normalizeName(request.getName());

        lockTree(workspaceId);
        if (name.equals(loaded.getName())) {
            // Không đổi thì không ghi, không bump — cùng bất biến đổi tên thư mục G3.
            return toAssetResponse(loaded);
        }
        // Trừ chính nó: đổi hoa thường của chính tên mình ("clip.mp4" → "Clip.mp4") không phải va tên.
        if (assetRepository.existsLiveNameInFolder(workspaceId, loaded.getFolderId(), lower(name), assetId)) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
        }
        // Bản đọc trước khoá cây có thể cũ (di chuyển chen vào) — CAS rowVersion bắt được, và index tên bắt phần còn lại.
        int expected = request.getExpectedRowVersion() != null ? request.getExpectedRowVersion() : loaded.getRowVersion();
        int updated;
        try {
            updated = assetRepository.casRename(workspaceId, assetId, expected, name, LocalDateTime.now(clock));
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
        }
        if (updated == 0) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_ROW_VERSION_MISMATCH);
        }

        AUDIT_LOG.info("event=REVIEW_ASSET_RENAMED userId={} workspaceId={} assetId={}", callerUserId, workspaceId, assetId);
        return toAssetResponse(assetRepository.findByIdAndDeletedAtIsNull(assetId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND)));
    }

    @Override
    @Transactional(readOnly = true)
    public ReviewAssetVersionsResponse listAssetVersions(String callerUserId, String assetId) {
        ReviewAsset asset = loadLiveAssetForMember(callerUserId, assetId);
        List<ReviewVersion> versions = versionRepository
                .findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(asset.getWorkspaceId(), assetId);
        return ReviewAssetVersionsResponse.builder()
                .asset(toAssetResponse(asset))
                .versions(versions.stream().map(v -> toVersionItem(v, asset.getCurrentVersionId())).toList())
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public SignedUrlResponse issueVersionDownloadUrl(String callerUserId, String versionId) {
        ReviewVersion version = versionRepository.findByIdAndDeletedAtIsNull(versionId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
        requireMemberOrNotFound(callerUserId, version.getWorkspaceId());
        // Version sống trong một asset đã vào thùng rác đi theo asset (P6) — không tải được qua đường nhân viên.
        ReviewAsset owner = assetRepository.findByIdAndDeletedAtIsNull(version.getAssetId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
        // Editor scope: only a file of their own projects and tasks downloads.
        editorFileScope.requireVisible(editorFileScope.of(callerUserId, version.getWorkspaceId()), owner);
        if (version.getPipelineStatus() != ReviewPipelineStatus.READY || version.getR2Key() == null) {
            throw new AppException(ErrorCode.REVIEW_VERSION_NOT_READY);
        }
        AUDIT_LOG.info("event=REVIEW_VERSION_DOWNLOAD_URL userId={} workspaceId={} versionId={}",
                callerUserId, version.getWorkspaceId(), versionId);
        return SignedUrlResponse.builder()
                .versionId(version.getId())
                .fileName(version.getFileName())
                .mimeType(version.getMimeType())
                .url(r2Storage.presignGetObject(version.getR2Key(), DOWNLOAD_URL_TTL, version.getFileName()))
                .expiresAt(LocalDateTime.now(clock).plus(DOWNLOAD_URL_TTL))
                .build();
    }

    /** Vào theo id asset: không có / thùng rác / không phải thành viên ⇒ đúng một mã {@code 1314}. */
    private ReviewAsset loadLiveAssetForMember(String callerUserId, String assetId) {
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
        requireMemberOrNotFound(callerUserId, asset.getWorkspaceId());
        // Editor scope: another project's file answers like a missing one.
        editorFileScope.requireVisible(editorFileScope.of(callerUserId, asset.getWorkspaceId()), asset);
        return asset;
    }

    private void requireMemberOrNotFound(String callerUserId, String workspaceId) {
        try {
            // AF A3 allowlist (b): link tải / danh sách version là đường lấy dữ liệu về khi LOCKED — IgnoringLock; đường ghi
            // dùng helper này vẫn chết ở assertWriteAllowed.
            workspaceAccessService.verifyAccessIgnoringLock(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        } catch (AppException e) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
    }

    private ReviewExplorerAssetResponse toAssetResponse(ReviewAsset asset) {
        ReviewVersion head = asset.getCurrentVersionId() == null ? null
                : versionRepository.findById(asset.getCurrentVersionId()).orElse(null);
        return toAssetResponses(asset.getWorkspaceId(), List.of(new ReviewAssetChildrenQuery.Row(asset, head, null))).get(0);
    }

    private ReviewAssetVersionsResponse.Item toVersionItem(ReviewVersion v, String currentVersionId) {
        boolean playable = v.getMediaKind() == ReviewMediaKind.VIDEO
                && v.getPipelineStatus() == ReviewPipelineStatus.READY && v.getMuxPlaybackId() != null;
        return ReviewAssetVersionsResponse.Item.builder()
                .id(v.getId())
                .versionNumber(v.getVersionNumber())
                .fileName(v.getFileName())
                .mimeType(v.getMimeType())
                .sizeBytes(v.getSizeBytes())
                .pipelineStatus(v.getPipelineStatus())
                .reviewState(v.getReviewState())
                .durationMs(v.getDurationMs())
                .width(v.getWidth())
                .height(v.getHeight())
                .fpsNumerator(v.getFpsNumerator())
                .fpsDenominator(v.getFpsDenominator())
                .uploaderId(v.getUploaderId())
                .commentCount(v.getCommentCount())
                .createdAt(v.getCreatedAt())
                .readyAt(v.getReadyAt())
                .current(v.getId().equals(currentVersionId))
                .playbackId(playable ? v.getMuxPlaybackId() : null)
                .thumbnailToken(playable ? tokenIssuer.issue(v.getMuxPlaybackId(), MuxPlaybackTokenIssuer.Audience.THUMBNAIL) : null)
                .build();
    }

    // ================================================================================ H5 · tách version / gộp stack

    @Override
    @Transactional
    public ReviewExplorerMutationResponses.Detach detachVersion(String callerUserId, String versionId) {
        ReviewVersion version = versionRepository.findByIdAndDeletedAtIsNull(versionId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
        requireMemberOrNotFound(callerUserId, version.getWorkspaceId());
        String workspaceId = version.getWorkspaceId();
        Workspace workspace = accessGuard.requireActiveWorkspace(workspaceId);
        editorFileScope.requireWriter(callerUserId, workspaceId); // editors read the explorer, never write it
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        lockTree(workspaceId);
        ReviewAsset source = lockLiveAsset(workspaceId, version.getAssetId());
        // Đọc lại version sau khoá: pipelineStatus / deletedAt có thể đã đổi từ lúc nạp (webhook, thùng rác).
        entityManager.refresh(version);
        if (version.getDeletedAt() != null || !source.getId().equals(version.getAssetId())) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
        if (ReviewAssetHeadPointer.IN_FLIGHT.contains(version.getPipelineStatus())) {
            throw new AppException(ErrorCode.REVIEW_VERSION_BUSY);
        }
        if (versionRepository.findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(
                workspaceId, source.getId()).size() <= 1) {
            throw new AppException(ErrorCode.REVIEW_VERSION_LAST_IN_STACK);
        }

        Set<String> taken = new HashSet<>(assetRepository.findLiveLowerNamesInFolder(workspaceId, source.getFolderId()));
        String name = uniqueFileName(assetNameFromFileName(version.getFileName()), taken);
        ReviewAsset detached;
        try {
            detached = assetRepository.saveAndFlush(ReviewAsset.builder()
                    .folderId(source.getFolderId())
                    .workspaceId(workspaceId)
                    .name(name)
                    .mediaKind(version.getMediaKind())
                    .createdById(callerUserId)
                    .build());
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
        }
        boolean wasHead = version.getId().equals(source.getCurrentVersionId());
        boolean ready = version.getPipelineStatus() == ReviewPipelineStatus.READY;
        versionRepository.moveToAsset(version.getId(), detached.getId(), version.getVersionNumber());
        ReviewVersionReadyEvent reverted = null;
        if (wasHead) {
            // TRƯỚC khi trỏ head asset mới: currentVersionId là UNIQUE (quan hệ 1-1 của schema) — nguồn còn giữ id này thì
            // setCurrentVersion bên dưới vỡ ràng buộc. Head nguồn LÙI về bản đã từng hiện ra ⇒ không bridge (quy ước 2 của H)
            // — except while the task is with the client (R5, W3 fix): the cut they were sent left this asset, and an older
            // one, maybe never sent, would be on their link. V7: links revoked here, the listener takes the task back.
            ReviewAssetHeadPointer.HeadChange change = headPointer.repoint(workspaceId, source.getId());
            if (change.changed()) {
                xyz.hustlytasker.review.util.ClientLinkRevoker.MovedBack movedBack =
                        clientLinkRevoker.revokeForMovedBackHead(workspaceId, source.getId());
                if (movedBack.taskWithTheClient()) {
                    reverted = new ReviewVersionReadyEvent(workspaceId, source.getId(), change.toVersionId(), callerUserId,
                            ReviewVersionReadyEvent.Cause.HEAD_REVERTED, movedBack.linksRevoked());
                }
            }
        }
        if (ready) {
            assetRepository.setCurrentVersion(detached.getId(), version.getId());
        }
        folderRepository.addToCounters(source.getFolderId(), 1, 0);
        if (reverted != null) {
            // After every @Modifying (F17-1).
            eventPublisher.publishEvent(reverted);
        }

        AUDIT_LOG.info("event=REVIEW_VERSION_DETACHED userId={} workspaceId={} versionId={} fromAssetId={} toAssetId={}",
                callerUserId, workspaceId, versionId, source.getId(), detached.getId());
        return ReviewExplorerMutationResponses.Detach.builder()
                .asset(toAssetResponse(requireLiveAsset(workspaceId, detached.getId())))
                .sourceAsset(toAssetResponse(requireLiveAsset(workspaceId, source.getId())))
                .build();
    }

    @Override
    @Transactional
    public ReviewExplorerMutationResponses.Stack stackAssets(String callerUserId, String targetAssetId,
                                                            StackReviewAssetsRequest request) {
        ReviewAsset loadedTarget = loadLiveAssetForMember(callerUserId, targetAssetId);
        String workspaceId = loadedTarget.getWorkspaceId();
        requireLiveAsset(workspaceId, request.getSourceAssetId());
        Workspace workspace = accessGuard.requireActiveWorkspace(workspaceId);
        editorFileScope.requireWriter(callerUserId, workspaceId); // editors read the explorer, never write it
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        if (targetAssetId.equals(request.getSourceAssetId())) {
            throw new AppException(ErrorCode.REVIEW_STACK_INVALID);
        }

        lockTree(workspaceId);
        // Hai hàng khoá theo id tăng dần (quy ước 1 của H).
        boolean targetFirst = targetAssetId.compareTo(request.getSourceAssetId()) < 0;
        ReviewAsset first = lockLiveAsset(workspaceId, targetFirst ? targetAssetId : request.getSourceAssetId());
        ReviewAsset second = lockLiveAsset(workspaceId, targetFirst ? request.getSourceAssetId() : targetAssetId);
        ReviewAsset target = targetFirst ? first : second;
        ReviewAsset source = targetFirst ? second : first;

        // Nguồn thuộc task khác ⇒ task đó mất asset review trong im lặng (hệ cũ cho gộp). Nguồn không task thì được.
        if (target.getMediaKind() != source.getMediaKind()
                || (source.getTaskId() != null && !source.getTaskId().equals(target.getTaskId()))) {
            throw new AppException(ErrorCode.REVIEW_STACK_INVALID);
        }
        List<ReviewVersion> sourceVersions = versionRepository
                .findByWorkspaceIdAndAssetIdOrderByVersionNumberAsc(workspaceId, source.getId());
        List<ReviewVersion> targetLive = versionRepository
                .findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(workspaceId, target.getId());
        boolean running = targetLive.stream().anyMatch(v -> ReviewAssetHeadPointer.IN_FLIGHT.contains(v.getPipelineStatus()))
                || sourceVersions.stream().anyMatch(v -> v.getDeletedAt() == null
                        && ReviewAssetHeadPointer.IN_FLIGHT.contains(v.getPipelineStatus()));
        if (running) {
            throw new AppException(ErrorCode.REVIEW_VERSION_BUSY);
        }
        if (assetRepository.isInAnyShareLink(source.getId())) {
            throw new AppException(ErrorCode.REVIEW_STACK_SOURCE_SHARED);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        int expected = request.getExpectedRowVersion() != null ? request.getExpectedRowVersion() : target.getRowVersion();
        if (assetRepository.casTouch(workspaceId, target.getId(), expected, now) == 0) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_ROW_VERSION_MISMATCH);
        }

        // Số tiếp sau số lớn nhất của đích KỂ CẢ bản trong thùng rác (UNIQUE(assetId, versionNumber)), giữ thứ tự nguồn.
        int nextNumber = versionRepository.currentMaxVersionNumber(target.getId()) + 1;
        List<String> merged = new ArrayList<>(sourceVersions.size());
        long liveBytes = 0L;
        for (ReviewVersion v : sourceVersions) {
            versionRepository.moveToAsset(v.getId(), target.getId(), nextNumber++);
            merged.add(v.getId());
            if (v.getDeletedAt() == null) {
                liveBytes += v.getSizeBytes() == null ? 0L : v.getSizeBytes();
            }
        }
        assetRepository.moveGuestSubscriptions(source.getId(), target.getId());
        assetRepository.hardDelete(workspaceId, source.getId());
        folderRepository.addToCounters(source.getFolderId(), -1, -liveBytes);
        folderRepository.addToCounters(target.getFolderId(), 0, liveBytes);

        // Head đích tiến lên bản nguồn ⇒ nội dung khách chưa thấy qua link của đích ⇒ bridge Q-RV-20. Phát SAU mọi @Modifying.
        ReviewAssetHeadPointer.HeadChange change = headPointer.repoint(workspaceId, target.getId());
        if (change.forward()) {
            // §9.2: a stack is the admin's act, not the editor's submission — the listener runs V7 only.
            int linksRevoked = clientLinkRevoker.revokeForNewHead(workspaceId, target.getId());
            eventPublisher.publishEvent(new ReviewVersionReadyEvent(
                    workspaceId, target.getId(), change.toVersionId(), change.toUploaderId(),
                    ReviewVersionReadyEvent.Cause.STACKED, linksRevoked));
        }

        AUDIT_LOG.info("event=REVIEW_ASSETS_STACKED userId={} workspaceId={} targetAssetId={} sourceAssetId={} versions={} bridged={}",
                callerUserId, workspaceId, target.getId(), source.getId(), merged.size(), change.forward());
        return ReviewExplorerMutationResponses.Stack.builder()
                .asset(toAssetResponse(requireLiveAsset(workspaceId, target.getId())))
                .mergedVersionIds(merged)
                .build();
    }

    /**
     * Khoá hàng asset và đọc lại DƯỚI khoá ({@code refresh}): {@code findAndLockById} trả bản đang nằm trong persistence
     * context nếu asset đã được nạp trước đó trong transaction — {@code deletedAt} cũ, kiểm sai.
     */
    private ReviewAsset lockLiveAsset(String workspaceId, String assetId) {
        ReviewAsset asset = assetRepository.findById(assetId)
                .filter(a -> workspaceId.equals(a.getWorkspaceId()))
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
        entityManager.refresh(asset, LockModeType.PESSIMISTIC_WRITE);
        if (asset.getDeletedAt() != null) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
        return asset;
    }

    private ReviewAsset requireLiveAsset(String workspaceId, String assetId) {
        return assetRepository.findByIdAndDeletedAtIsNull(assetId)
                .filter(a -> workspaceId.equals(a.getWorkspaceId()))
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
    }

    /** Tên file của version làm tên asset: "/" là dấu phân cách relPath (H7) nên đổi thành "_"; trống ⇒ "file"; cắt 255. */
    static String assetNameFromFileName(String fileName) {
        String name = fileName == null ? "" : fileName.replace('/', '_').trim();
        if (name.isEmpty()) {
            name = "file";
        }
        return name.length() > NAME_MAX ? name.substring(0, NAME_MAX) : name;
    }

    /**
     * Quy ước 4 của H cho asset TẠO MỚI (tách H5, copy H6): " (n)" chèn TRƯỚC đuôi file ({@code clip (2).mp4}), so không phân
     * biệt hoa thường, cắt gốc tên để vẫn ≤ 255. Khuôn {@code PortalDocumentServiceImpl.uniqueFileName}; thư mục dùng
     * {@link #uniqueName} (không có đuôi để chèn trước).
     */
    static String uniqueFileName(String base, Set<String> takenLower) {
        if (!takenLower.contains(lower(base))) {
            return base;
        }
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String extension = dot > 0 ? base.substring(dot) : "";
        for (int i = 2; i <= MAX_NAME_SUFFIX; i++) {
            String suffix = " (" + i + ")";
            int room = Math.max(1, NAME_MAX - suffix.length() - extension.length());
            String candidate = (stem.length() > room ? stem.substring(0, room) : stem) + suffix + extension;
            if (!takenLower.contains(lower(candidate))) {
                return candidate;
            }
        }
        throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
    }

    // ================================================================================ H6 · copy dùng chung media

    @Override
    @Transactional
    public ReviewExplorerMutationResponses.Copy copyItems(String callerUserId, CopyReviewItemsRequest request) {
        Workspace workspace = accessGuard.requireActiveWorkspaceAccess(callerUserId, request.getWorkspaceId(), WorkspaceRole.MEMBER);
        editorFileScope.requireWriter(callerUserId, workspace.getId()); // editors read the explorer, never write it
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        String workspaceId = workspace.getId();
        String targetId = isBlank(request.getTargetFolderId())
                ? folderPathResolver.ensureRootFolder(workspaceId, callerUserId).getId()
                : request.getTargetFolderId();

        lockTree(workspaceId);
        ReviewFolder target = requireLiveFolder(workspaceId, targetId);

        Set<String> folderIds = new LinkedHashSet<>();
        Set<String> assetIds = new LinkedHashSet<>();
        for (CopyReviewItemsRequest.Item item : request.getItems()) {
            switch (item.getType()) {
                case FOLDER -> folderIds.add(item.getId());
                case ASSET -> assetIds.add(item.getId());
                default -> throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
            }
        }
        // Nạp SAU khoá cây: không có entity cũ nào trong persistence context để đọc nhầm.
        List<ReviewFolder> folders = folderIds.isEmpty() ? List.of()
                : folderRepository.findByWorkspaceIdAndIdIn(workspaceId, folderIds).stream()
                        .filter(f -> f.getDeletedAt() == null).toList();
        List<ReviewAsset> assets = assetIds.isEmpty() ? List.of()
                : assetRepository.findByWorkspaceIdAndIdIn(workspaceId, assetIds).stream()
                        .filter(a -> a.getDeletedAt() == null).toList();
        if (folders.size() != folderIds.size() || assets.size() != assetIds.size()) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
        if (folders.stream().anyMatch(ReviewExplorerServiceImpl::isSystem)) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_SYSTEM);
        }

        List<ReviewFolder> lookupSeed = new ArrayList<>(folders);
        lookupSeed.add(target);
        FolderLookup lookup = new FolderLookup(workspaceId, lookupSeed);
        List<ReviewFolder> topFolders = new ArrayList<>();
        for (ReviewFolder folder : folders) {
            if (lookup.chainHitsAny(target.getId(), Set.of(folder.getId()))) {
                throw new AppException(ErrorCode.REVIEW_FOLDER_CYCLE);
            }
            if (folder.getParentId() == null || !lookup.chainHitsAny(folder.getParentId(), folderIds)) {
                topFolders.add(folder);            // thư mục nằm trong một thư mục cũng được chọn thì đi theo cha
            }
        }
        List<ReviewAsset> topAssets = assets.stream()
                .filter(a -> !lookup.chainHitsAny(a.getFolderId(), folderIds))
                .toList();

        // ── BFS cây con CHỈ qua thư mục sống; phanh sớm ở trần hàng ────────────────────────────────
        Map<String, List<ReviewFolder>> childrenByParent = new HashMap<>();
        List<String> subtreeFolderIds = new ArrayList<>();
        int tallest = 0;
        for (ReviewFolder top : topFolders) {
            subtreeFolderIds.add(top.getId());
            Set<String> frontier = Set.of(top.getId());
            int height = 0;
            while (true) {
                List<ReviewFolder> children = folderRepository.findByWorkspaceIdAndParentIdInAndDeletedAtIsNull(workspaceId, frontier);
                if (children.isEmpty()) {
                    break;
                }
                guardWalk(++height, workspaceId);
                Set<String> next = new LinkedHashSet<>();
                for (ReviewFolder child : children) {
                    childrenByParent.computeIfAbsent(child.getParentId(), k -> new ArrayList<>()).add(child);
                    subtreeFolderIds.add(child.getId());
                    next.add(child.getId());
                }
                if (subtreeFolderIds.size() > COPY_ROW_CAP) {
                    throw new AppException(ErrorCode.REVIEW_COPY_TOO_LARGE);
                }
                frontier = next;
            }
            tallest = Math.max(tallest, height);
        }

        // ── Asset: chỉ head READY có bản gốc R2 mới có gì để dùng chung ──────────────────────────────
        List<ReviewAsset> candidates = new ArrayList<>(topAssets);
        if (!subtreeFolderIds.isEmpty()) {
            candidates.addAll(assetRepository.findByWorkspaceIdAndFolderIdInAndDeletedAtIsNull(workspaceId, subtreeFolderIds));
        }
        Set<String> headIds = new HashSet<>();
        candidates.forEach(a -> {
            if (a.getCurrentVersionId() != null) {
                headIds.add(a.getCurrentVersionId());
            }
        });
        Map<String, ReviewVersion> heads = new HashMap<>();
        versionRepository.findAllById(headIds).forEach(v -> heads.put(v.getId(), v));
        List<ReviewAsset> copyable = new ArrayList<>();
        List<String> skippedAssetIds = new ArrayList<>();
        for (ReviewAsset asset : candidates) {
            ReviewVersion head = heads.get(asset.getCurrentVersionId());
            boolean shareable = head != null && head.getDeletedAt() == null && asset.getId().equals(head.getAssetId())
                    && head.getPipelineStatus() == ReviewPipelineStatus.READY && head.getR2Key() != null;
            if (shareable) {
                copyable.add(asset);
            } else {
                skippedAssetIds.add(asset.getId());
            }
        }
        if (subtreeFolderIds.size() + copyable.size() > COPY_ROW_CAP) {
            throw new AppException(ErrorCode.REVIEW_COPY_TOO_LARGE);
        }
        if (!topFolders.isEmpty() && target.getDepth() + 1 + tallest > MAX_DEPTH) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_MAX_DEPTH);
        }
        // Q-RV-21: hạn mức theo từng hàng version — bản copy cộng đủ byte dù R2 không tốn thêm.
        long copiedBytes = copyable.stream()
                .mapToLong(a -> nullToZero(heads.get(a.getCurrentVersionId()).getSizeBytes()))
                .sum();
        quotaService.assertCanStore(workspace.getProfileId(), copiedBytes);

        // ── Ghi: thư mục cha trước con, rồi asset + version + head ───────────────────────────────────
        Set<String> takenFolderNames = liveChildFolderNames(workspaceId, target.getId(), null);
        Set<String> takenAssetNames = new HashSet<>(assetRepository.findLiveLowerNamesInFolder(workspaceId, target.getId()));
        List<ReviewExplorerMutationResponses.Copied> copied = new ArrayList<>();
        Map<String, ReviewFolder> copyBySourceFolder = new HashMap<>();
        for (ReviewFolder top : topFolders) {
            String name = uniqueName(top.getName(), takenFolderNames);
            takenFolderNames.add(lower(name));
            ReviewFolder created = insertFolder(newFolder(workspaceId, target, name, callerUserId));
            copyBySourceFolder.put(top.getId(), created);
            copied.add(copiedRef(ReviewTrashItemType.FOLDER, top.getId(), created.getId()));
            copySubfolders(workspaceId, top.getId(), created, childrenByParent, copyBySourceFolder, copied, callerUserId);
        }

        Set<String> topAssetIds = new HashSet<>();
        topAssets.forEach(a -> topAssetIds.add(a.getId()));
        LocalDateTime now = LocalDateTime.now(clock);
        Map<String, long[]> countersByFolder = new HashMap<>();
        for (ReviewAsset source : copyable) {
            ReviewVersion head = heads.get(source.getCurrentVersionId());
            boolean top = topAssetIds.contains(source.getId());
            String folderId = top ? target.getId() : copyBySourceFolder.get(source.getFolderId()).getId();
            String name = source.getName();
            if (top) {
                name = uniqueFileName(name, takenAssetNames);
                takenAssetNames.add(lower(name));
            }
            ReviewAsset copyAsset;
            try {
                copyAsset = assetRepository.saveAndFlush(ReviewAsset.builder()
                        .folderId(folderId)
                        .workspaceId(workspaceId)
                        .name(name)
                        .mediaKind(source.getMediaKind())
                        .createdById(callerUserId)
                        .build());
            } catch (DataIntegrityViolationException e) {
                // Upload không cầm khoá cây: một file trùng tên vừa được đẩy vào thư mục đích.
                throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
            }
            ReviewVersion copyVersion = versionRepository.saveAndFlush(ReviewVersion.builder()
                    .assetId(copyAsset.getId())
                    .versionNumber(1)
                    .workspaceId(workspaceId)
                    .fileName(head.getFileName())
                    .mediaKind(head.getMediaKind())
                    .mimeType(head.getMimeType())
                    .sizeBytes(head.getSizeBytes())
                    .pipelineStatus(ReviewPipelineStatus.READY)
                    // Khuôn ảnh READY — không DRAFT như hệ cũ: trang khách lọc bỏ DRAFT.
                    .reviewState(ReviewState.AWAITING_REVIEW)
                    .uploadedAt(head.getUploadedAt())
                    .readyAt(now)
                    .durationMs(head.getDurationMs())
                    .fpsNumerator(head.getFpsNumerator())
                    .fpsDenominator(head.getFpsDenominator())
                    .width(head.getWidth())
                    .height(head.getHeight())
                    .videoCodec(head.getVideoCodec())
                    .audioCodec(head.getAudioCodec())
                    .r2Key(head.getR2Key())
                    .thumbnailKey(head.getThumbnailKey())
                    // AF C2: preview (hoặc kết luận "không sinh được") dùng chung như thumbnail — cùng byte nguồn, purge đếm tham chiếu.
                    .previewKey(head.getPreviewKey())
                    .previewFailedAt(head.getPreviewFailedAt())
                    .thumbTime(head.getThumbTime())
                    .muxPlaybackId(head.getMuxPlaybackId())
                    // muxAssetId UNIQUE — ở lại bản gốc; purge chuyển giao khi bản gốc đi (H1).
                    .muxAssetId(null)
                    .uploaderId(head.getUploaderId())
                    .build());
            assetRepository.setCurrentVersion(copyAsset.getId(), copyVersion.getId());
            long[] counter = countersByFolder.computeIfAbsent(folderId, k -> new long[2]);
            counter[0]++;
            counter[1] += nullToZero(head.getSizeBytes());
            copied.add(copiedRef(ReviewTrashItemType.ASSET, source.getId(), copyAsset.getId()));
        }
        countersByFolder.forEach((folderId, c) -> folderRepository.addToCounters(folderId, (int) c[0], c[1]));

        AUDIT_LOG.info("event=REVIEW_ITEMS_COPIED userId={} workspaceId={} targetFolderId={} folders={} assets={} skipped={} bytes={}",
                callerUserId, workspaceId, target.getId(), copyBySourceFolder.size(), copyable.size(), skippedAssetIds.size(),
                copiedBytes);
        return ReviewExplorerMutationResponses.Copy.builder().copied(copied).skippedAssetIds(skippedAssetIds).build();
    }

    /** Cấp dưới giữ nguyên tên: anh em trong một thư mục nguồn vốn đã khác nhau, thư mục mới thì rỗng. */
    private void copySubfolders(String workspaceId, String sourceParentId, ReviewFolder copyParent,
                                Map<String, List<ReviewFolder>> childrenByParent, Map<String, ReviewFolder> copyBySourceFolder,
                                List<ReviewExplorerMutationResponses.Copied> copied, String callerUserId) {
        for (ReviewFolder child : childrenByParent.getOrDefault(sourceParentId, List.of())) {
            ReviewFolder created = insertFolder(newFolder(workspaceId, copyParent, child.getName(), callerUserId));
            copyBySourceFolder.put(child.getId(), created);
            copied.add(copiedRef(ReviewTrashItemType.FOLDER, child.getId(), created.getId()));
            copySubfolders(workspaceId, child.getId(), created, childrenByParent, copyBySourceFolder, copied, callerUserId);
        }
    }

    private static ReviewFolder newFolder(String workspaceId, ReviewFolder parent, String name, String callerUserId) {
        return ReviewFolder.builder()
                .workspaceId(workspaceId)
                .parentId(parent.getId())
                .name(name)
                .path(childPath(parent.getPath(), name))
                .depth(parent.getDepth() + 1)
                .createdById(callerUserId)
                .build();
    }

    private static ReviewExplorerMutationResponses.Copied copiedRef(ReviewTrashItemType type, String sourceId, String newId) {
        return ReviewExplorerMutationResponses.Copied.builder().type(type).sourceId(sourceId).newId(newId).build();
    }

    private static long nullToZero(Long value) {
        return value == null ? 0L : value;
    }

    // ================================================================================ H7 · manifest tải cả thư mục

    @Override
    @Transactional(readOnly = true)
    public ReviewFolderManifestResponse getFolderManifest(String callerUserId, String folderId, String workspaceId) {
        ReviewFolder container;
        String ws;
        if (ROOT_ALIAS.equals(folderId)) {
            if (isBlank(workspaceId)) {
                throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
            }
            workspaceAccessService.verifyAccessIgnoringLock(callerUserId, workspaceId, WorkspaceRole.MEMBER); // AF A3 allowlist (b)
            ws = workspaceId;
            container = folderRepository.findBySystemKey(ReviewFolderPathResolver.rootSystemKey(workspaceId))
                    .filter(f -> f.getDeletedAt() == null)
                    .orElse(null);
        } else {
            container = loadLiveFolderForMember(callerUserId, folderId);
            ws = container.getWorkspaceId();
        }
        // Editor scope: an editor downloads a whole folder only when all of it is theirs — never the root, never a
        // folder above theirs (which holds other projects).
        Optional<xyz.hustlytasker.review.util.EditorFileScope.Scope> scope = editorFileScope.of(callerUserId, ws);
        if (scope.isPresent() && (container == null || !scope.get().canOpen(container))) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
        // SAU kiểm quyền: người ngoài không đốt được lượt của ai, và 404 vẫn trả lời như id bịa.
        if (!rateLimitService.isReviewManifestAllowed(callerUserId, ws)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        LocalDateTime expiresAt = LocalDateTime.now(clock).plus(DOWNLOAD_URL_TTL);
        if (container == null) {
            // Workspace chưa từng upload: đường đọc không dựng gốc.
            return ReviewFolderManifestResponse.builder().fileCount(0).totalBytes(0L).expiresAt(expiresAt).files(List.of()).build();
        }

        // ── Cây con CHỈ qua thư mục sống: con của thư mục trong thùng rác không với tới được ─────────────────
        Map<String, String> dirByFolderId = new HashMap<>(Map.of(container.getId(), ""));
        Map<String, Set<String>> usedNamesByDir = new HashMap<>();
        Collection<String> frontier = List.of(container.getId());
        int steps = 0;
        while (!frontier.isEmpty()) {
            guardWalk(++steps, ws);
            List<ReviewFolder> children = new ArrayList<>(
                    folderRepository.findByWorkspaceIdAndParentIdInAndDeletedAtIsNull(ws, frontier));
            children.sort(Comparator.comparing(ReviewFolder::getName).thenComparing(ReviewFolder::getId));
            List<String> next = new ArrayList<>();
            for (ReviewFolder child : children) {
                String parentDir = dirByFolderId.get(child.getParentId());
                Set<String> used = usedNamesByDir.computeIfAbsent(parentDir, k -> new HashSet<>());
                String segment = uniqueName(sanitizeSegment(child.getName()), used);
                used.add(lower(segment));
                dirByFolderId.put(child.getId(), parentDir + segment + "/");
                next.add(child.getId());
            }
            if (dirByFolderId.size() > TREE_CAP) {
                throw new AppException(ErrorCode.REVIEW_TREE_TOO_LARGE);
            }
            frontier = next;
        }

        List<ReviewAsset> assets = assetRepository.findByWorkspaceIdAndFolderIdInAndDeletedAtIsNull(ws, dirByFolderId.keySet());
        Set<String> headIds = new HashSet<>();
        assets.forEach(a -> {
            if (a.getCurrentVersionId() != null) {
                headIds.add(a.getCurrentVersionId());
            }
        });
        Map<String, ReviewVersion> heads = new HashMap<>();
        versionRepository.findAllById(headIds).forEach(v -> heads.put(v.getId(), v));
        List<ManifestEntry> entries = new ArrayList<>();
        for (ReviewAsset asset : assets) {
            ReviewVersion head = heads.get(asset.getCurrentVersionId());
            if (head != null && head.getDeletedAt() == null && asset.getId().equals(head.getAssetId())
                    && head.getPipelineStatus() == ReviewPipelineStatus.READY && head.getR2Key() != null) {
                String raw = head.getFileName() == null || head.getFileName().isBlank() ? "file" : head.getFileName();
                entries.add(new ManifestEntry(dirByFolderId.get(asset.getFolderId()), sanitizeSegment(raw), raw, asset, head));
            }
        }
        // Không cắt im lặng (§6): thư mục thiếu tệp trông y hệt thư mục đủ.
        if (entries.size() > MANIFEST_FILE_CAP) {
            throw new AppException(ErrorCode.REVIEW_MANIFEST_TOO_LARGE);
        }

        // Thứ tự cố định TRƯỚC khi gán " (n)" — cùng dữ liệu thì cùng tên trên máy người tải.
        entries.sort(Comparator.comparing(ManifestEntry::dir).thenComparing(ManifestEntry::sanitized)
                .thenComparing(ManifestEntry::original).thenComparing(e -> e.asset().getId()));
        List<String[]> named = new ArrayList<>(entries.size());
        long totalBytes = 0L;
        List<ReviewFolderManifestResponse.File> files = new ArrayList<>(entries.size());
        for (ManifestEntry entry : entries) {
            Set<String> used = usedNamesByDir.computeIfAbsent(entry.dir(), k -> new HashSet<>());
            String name = uniqueFileName(entry.sanitized(), used);
            used.add(lower(name));
            named.add(new String[]{entry.dir(), name});
            ReviewVersion head = entry.head();
            files.add(ReviewFolderManifestResponse.File.builder()
                    .versionId(head.getId())
                    .assetId(entry.asset().getId())
                    .relPath(entry.dir() + name)
                    .sizeBytes(head.getSizeBytes())
                    .mimeType(head.getMimeType())
                    .url(r2Storage.presignGetObject(head.getR2Key(), DOWNLOAD_URL_TTL, name))
                    .build());
            totalBytes += nullToZero(head.getSizeBytes());
        }
        // Sắp theo thư mục rồi tên SAU khi gán — tên " (n)" mới là tên người dùng thấy.
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            order.add(i);
        }
        order.sort(Comparator.<Integer, String>comparing(i -> named.get(i)[0]).thenComparing(i -> named.get(i)[1]));
        List<ReviewFolderManifestResponse.File> sorted = order.stream().map(files::get).toList();

        AUDIT_LOG.info("event=REVIEW_FOLDER_MANIFEST userId={} workspaceId={} folderId={} files={} bytes={}",
                callerUserId, ws, container.getId(), sorted.size(), totalBytes);
        return ReviewFolderManifestResponse.builder()
                .folderId(container.getId())
                .folderName(container.getName())
                .fileCount(sorted.size())
                .totalBytes(totalBytes)
                .expiresAt(expiresAt)
                .files(sorted)
                .build();
    }

    private record ManifestEntry(String dir, String sanitized, String original, ReviewAsset asset, ReviewVersion head) {
    }

    /** Một segment đường dẫn an toàn trên mọi hệ điều hành: ký tự cấm Windows + điều khiển ⇒ "_", "." / ".." ⇒ "_". */
    static String sanitizeSegment(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (char c : raw.toCharArray()) {
            out.append(c < 0x20 || c == 0x7F || "/\\:*?\"<>|".indexOf(c) >= 0 ? '_' : c);
        }
        String segment = out.toString().trim();
        return segment.isEmpty() || segment.equals(".") || segment.equals("..") ? "_" : segment;
    }

    // ================================================================================ H2 · tạo cây khi kéo thả thư mục

    @Override
    @Transactional
    public ReviewExplorerMutationResponses.FolderBatch createFolderBatch(String callerUserId,
                                                                         CreateReviewFolderBatchRequest request) {
        Workspace workspace = accessGuard.requireActiveWorkspaceAccess(callerUserId, request.getWorkspaceId(), WorkspaceRole.MEMBER);
        editorFileScope.requireWriter(callerUserId, workspace.getId()); // editors read the explorer, never write it
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        String workspaceId = workspace.getId();
        List<String> rawPaths = request.getPaths() == null ? List.of() : request.getPaths();
        if (rawPaths.size() > BATCH_PATH_CAP) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_BATCH_TOO_LARGE);
        }

        // Mọi tiền tố. Tạo khử trùng KHÔNG phân biệt hoa thường (khoá = lower); map trả về giữ MỌI cách viết client gửi để
        // client tra đúng chuỗi nó đã chuẩn hoá. Cách viết đầu tiên của một khoá là tên thư mục được tạo.
        Map<String, List<String>> segmentsByKey = new LinkedHashMap<>();
        Map<String, String> keyBySpelling = new LinkedHashMap<>();
        for (String raw : rawPaths) {
            if (raw == null) {
                continue;
            }
            List<String> segments = new ArrayList<>();
            for (String part : raw.split("/", -1)) {
                if (part.isBlank()) {
                    continue;
                }
                segments.add(normalizeName(part));
                String spelling = String.join("/", segments);
                String key = lower(spelling);
                segmentsByKey.putIfAbsent(key, List.copyOf(segments));
                keyBySpelling.putIfAbsent(spelling, key);
            }
        }
        if (segmentsByKey.size() > BATCH_PATH_CAP) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_BATCH_TOO_LARGE);
        }

        String parentId = isBlank(request.getParentId())
                ? folderPathResolver.ensureRootFolder(workspaceId, callerUserId).getId()
                : request.getParentId();
        lockTree(workspaceId);
        ReviewFolder parent = requireLiveFolder(workspaceId, parentId);
        int deepest = segmentsByKey.values().stream().mapToInt(List::size).max().orElse(0);
        if (parent.getDepth() + deepest > MAX_DEPTH) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_MAX_DEPTH);
        }

        // Nông trước: cha của mọi tiền tố đã có trong byKey khi tới lượt con.
        List<Map.Entry<String, List<String>>> ordered = new ArrayList<>(segmentsByKey.entrySet());
        ordered.sort(Comparator.comparingInt(e -> e.getValue().size()));
        Map<String, ReviewFolder> byKey = new HashMap<>();
        Map<String, Map<String, ReviewFolder>> liveChildrenByParent = new HashMap<>();
        int created = 0;
        for (Map.Entry<String, List<String>> entry : ordered) {
            List<String> segments = entry.getValue();
            ReviewFolder container = segments.size() == 1
                    ? parent
                    : byKey.get(lower(String.join("/", segments.subList(0, segments.size() - 1))));
            String name = segments.get(segments.size() - 1);
            Map<String, ReviewFolder> siblings = liveChildrenByParent.computeIfAbsent(
                    container.getId(), id -> liveChildFoldersByLowerName(workspaceId, id));
            ReviewFolder folder = siblings.get(lower(name));
            if (folder == null) {
                folder = insertFolder(ReviewFolder.builder()
                        .workspaceId(workspaceId)
                        .parentId(container.getId())
                        .name(name)
                        .path(childPath(container.getPath(), name))
                        .depth(container.getDepth() + 1)
                        .createdById(callerUserId)
                        .build());
                siblings.put(lower(name), folder);
                liveChildrenByParent.put(folder.getId(), new HashMap<>());
                created++;
            }
            byKey.put(entry.getKey(), folder);
        }

        Map<String, String> map = new LinkedHashMap<>();
        keyBySpelling.forEach((spelling, key) -> map.put(spelling, byKey.get(key).getId()));
        AUDIT_LOG.info("event=REVIEW_FOLDER_BATCH userId={} workspaceId={} parentId={} paths={} created={}",
                callerUserId, workspaceId, parent.getId(), segmentsByKey.size(), created);
        return ReviewExplorerMutationResponses.FolderBatch.builder()
                .parentId(parent.getId()).map(map).created(created).build();
    }

    private Map<String, ReviewFolder> liveChildFoldersByLowerName(String workspaceId, String parentId) {
        Map<String, ReviewFolder> out = new HashMap<>();
        for (ReviewFolder child : folderRepository.findByWorkspaceIdAndParentIdAndDeletedAtIsNullOrderByNameAsc(workspaceId, parentId)) {
            out.putIfAbsent(lower(child.getName()), child);
        }
        return out;
    }

    // ================================================================================ Chung

    private void lockTree(String workspaceId) {
        folderRepository.acquireAdvisoryLock(TREE_LOCK_PREFIX + workspaceId);
    }

    /** Vào theo id thư mục: không có / trong thùng rác / không phải thành viên ⇒ đúng một mã, kiểm quyền trước khi lộ gì. */
    private ReviewFolder loadLiveFolderForMember(String callerUserId, String folderId) {
        ReviewFolder folder = folderRepository.findByIdAndDeletedAtIsNull(folderId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
        try {
            // AF A3 allowlist (b): thư mục con / manifest theo folderId — cùng lý lẽ requireMemberOrNotFound.
            workspaceAccessService.verifyAccessIgnoringLock(callerUserId, folder.getWorkspaceId(), WorkspaceRole.MEMBER);
        } catch (AppException e) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
        return folder;
    }

    private ReviewFolder requireLiveFolder(String workspaceId, String folderId) {
        return folderRepository.findByIdAndDeletedAtIsNull(folderId)
                .filter(f -> workspaceId.equals(f.getWorkspaceId()))
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
    }

    private ReviewFolder insertFolder(ReviewFolder folder) {
        try {
            return folderRepository.saveAndFlush(folder);
        } catch (DataIntegrityViolationException e) {
            // Khoá cây chặn mọi người tạo thư mục khác; còn lại chỉ upload tạo thư mục task (tên = taskId) — va thật hiếm.
            throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
        }
    }

    /** Tên (đã hạ chữ thường) của thư mục con sống, trừ {@code excludeId} — đổi tên không va với chính nó. */
    private Set<String> liveChildFolderNames(String workspaceId, String parentId, String excludeId) {
        Set<String> names = new HashSet<>();
        for (ReviewFolder sibling : folderRepository.findByWorkspaceIdAndParentIdAndDeletedAtIsNullOrderByNameAsc(workspaceId, parentId)) {
            if (!sibling.getId().equals(excludeId)) {
                names.add(lower(sibling.getName()));
            }
        }
        return names;
    }

    /**
     * Viết lại {@code path}/{@code depth} cho mọi hậu duệ, KỂ CẢ hàng trong thùng rác (quy ước 5). Cùng khuôn
     * {@code ReviewTrashServiceImpl.rewriteDescendantPaths} nhưng đọc từ DB theo tầng thay vì theo mẻ khôi phục.
     */
    private void rewriteSubtreePaths(String workspaceId, String rootId, String rootPath, int rootDepth) {
        Map<String, String> pathById = new HashMap<>(Map.of(rootId, rootPath));
        Map<String, Integer> depthById = new HashMap<>(Map.of(rootId, rootDepth));
        Set<String> frontier = Set.of(rootId);
        int steps = 0;
        while (!frontier.isEmpty()) {
            guardWalk(++steps, workspaceId);
            Set<String> next = new LinkedHashSet<>();
            for (ReviewFolder child : folderRepository.findByWorkspaceIdAndParentIdIn(workspaceId, frontier)) {
                String path = childPath(pathById.get(child.getParentId()), child.getName());
                int depth = depthById.get(child.getParentId()) + 1;
                folderRepository.rewritePath(workspaceId, child.getId(), path, depth);
                pathById.put(child.getId(), path);
                depthById.put(child.getId(), depth);
                next.add(child.getId());
            }
            frontier = next;
        }
    }

    /** Số tầng dưới {@code rootId} (0 = không có con), kể cả hậu duệ trong thùng rác — khôi phục sau này không được vượt 20. */
    private int subtreeHeight(String workspaceId, String rootId) {
        Set<String> frontier = Set.of(rootId);
        int height = 0;
        while (true) {
            List<ReviewFolder> children = folderRepository.findByWorkspaceIdAndParentIdIn(workspaceId, frontier);
            if (children.isEmpty()) {
                return height;
            }
            guardWalk(++height, workspaceId);
            Set<String> next = new LinkedHashSet<>();
            children.forEach(c -> next.add(c.getId()));
            frontier = next;
        }
    }

    private void guardWalk(int steps, String workspaceId) {
        if (steps > MAX_WALK) {
            log.error("review.explorer.walk_exceeded workspaceId={} steps={} — nghi ngờ chu trình parentId trong ReviewFolder",
                    workspaceId, steps);
            throw new AppException(ErrorCode.INTERNAL_SERVER_ERROR);
        }
    }

    private Map<String, Long> liveBytesByAsset(String workspaceId, Collection<ReviewAsset> assets) {
        if (assets.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> out = new HashMap<>();
        for (Object[] row : versionRepository.liveStatsByAsset(workspaceId, assets.stream().map(ReviewAsset::getId).toList())) {
            out.put((String) row[0], ((Number) row[3]).longValue());
        }
        return out;
    }

    private List<ReviewFolderResponse> toFolderResponses(String workspaceId, List<ReviewFolder> folders, boolean withPreview) {
        if (folders.isEmpty()) {
            return List.of();
        }
        List<String> ids = folders.stream().map(ReviewFolder::getId).toList();
        Map<String, Long> childFolders = countMap(folderRepository.countLiveChildrenByParent(workspaceId, ids));
        Map<String, Long> childAssets = countMap(assetRepository.countLiveByFolder(workspaceId, ids));
        Map<String, Long> bytes = countMap(folderRepository.sumLiveSubtreeBytes(workspaceId, ids));
        Map<String, List<ReviewFolderResponse.Tile>> tiles = withPreview
                ? previewTiles(workspaceId, ids.subList(0, Math.min(ids.size(), PREVIEW_FOLDER_CAP)))
                : Map.of();

        List<ReviewFolderResponse> out = new ArrayList<>(folders.size());
        for (ReviewFolder f : folders) {
            long itemCount = childFolders.getOrDefault(f.getId(), 0L) + childAssets.getOrDefault(f.getId(), 0L);
            List<ReviewFolderResponse.Tile> folderTiles = tiles.getOrDefault(f.getId(), List.of());
            out.add(ReviewFolderResponse.builder()
                    .id(f.getId())
                    .workspaceId(f.getWorkspaceId())
                    .parentId(f.getParentId())
                    .name(f.getName())
                    .origin(f.getSystemKey() != null || f.getTaskId() != null ? "AUTO" : "MANUAL")
                    .taskId(f.getTaskId())
                    .itemCount(itemCount)
                    .totalBytes(bytes.getOrDefault(f.getId(), 0L))
                    .createdById(f.getCreatedById())
                    .createdAt(f.getCreatedAt())
                    .updatedAt(f.getUpdatedAt())
                    .rowVersion(f.getRowVersion())
                    .preview(folderTiles.isEmpty() ? null : ReviewFolderResponse.Preview.builder()
                            .tiles(folderTiles).more(Math.max(0, itemCount - folderTiles.size())).build())
                    .build());
        }
        return out;
    }

    private Map<String, List<ReviewFolderResponse.Tile>> previewTiles(String workspaceId, List<String> folderIds) {
        Map<String, List<ReviewFolderResponse.Tile>> out = new HashMap<>();
        for (Object[] row : assetRepository.findPreviewTiles(workspaceId, folderIds)) {
            ReviewMediaKind kind = ReviewMediaKind.valueOf((String) row[2]);
            String playbackId = (String) row[4];
            boolean playable = kind == ReviewMediaKind.VIDEO
                    && ReviewPipelineStatus.READY.name().equals(row[3]) && playbackId != null;
            out.computeIfAbsent((String) row[1], k -> new ArrayList<>()).add(ReviewFolderResponse.Tile.builder()
                    .kind(kind)
                    .playbackId(playable ? playbackId : null)
                    .thumbnailToken(playable ? tokenIssuer.issue(playbackId, MuxPlaybackTokenIssuer.Audience.THUMBNAIL) : null)
                    .build());
        }
        return out;
    }

    private List<ReviewExplorerAssetResponse> toAssetResponses(String workspaceId, List<ReviewAssetChildrenQuery.Row> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, Object[]> stats = new HashMap<>();
        for (Object[] row : versionRepository.liveStatsByAsset(workspaceId, rows.stream().map(r -> r.asset().getId()).toList())) {
            stats.put((String) row[0], row);
        }
        List<ReviewExplorerAssetResponse> out = new ArrayList<>(rows.size());
        for (ReviewAssetChildrenQuery.Row row : rows) {
            ReviewAsset a = row.asset();
            ReviewVersion head = row.head() != null && row.head().getDeletedAt() == null ? row.head() : null;
            Object[] s = stats.get(a.getId());
            out.add(ReviewExplorerAssetResponse.builder()
                    .id(a.getId())
                    .workspaceId(a.getWorkspaceId())
                    .folderId(a.getFolderId())
                    .taskId(a.getTaskId())
                    .clientId(a.getClientId())
                    .mediaKind(a.getMediaKind())
                    .name(a.getName())
                    .statusId(a.getStatusId())
                    .currentVersionId(a.getCurrentVersionId())
                    .versionCount(s == null ? 0L : ((Number) s[1]).longValue())
                    .commentCountTotal(s == null ? 0L : ((Number) s[2]).longValue())
                    .createdById(a.getCreatedById())
                    .createdAt(a.getCreatedAt())
                    .rowVersion(a.getRowVersion())
                    .currentVersion(head == null ? null : toCurrentVersion(head))
                    .build());
        }
        return out;
    }

    private ReviewExplorerAssetResponse.CurrentVersion toCurrentVersion(ReviewVersion v) {
        boolean playable = v.getMediaKind() == ReviewMediaKind.VIDEO
                && v.getPipelineStatus() == ReviewPipelineStatus.READY && v.getMuxPlaybackId() != null;
        return ReviewExplorerAssetResponse.CurrentVersion.builder()
                .id(v.getId())
                .versionNumber(v.getVersionNumber())
                .fileName(v.getFileName())
                .mimeType(v.getMimeType())
                .sizeBytes(v.getSizeBytes())
                .pipelineStatus(v.getPipelineStatus())
                .reviewState(v.getReviewState())
                .durationMs(v.getDurationMs())
                .width(v.getWidth())
                .height(v.getHeight())
                .uploaderId(v.getUploaderId())
                .commentCount(v.getCommentCount())
                .readyAt(v.getReadyAt())
                .playbackId(playable ? v.getMuxPlaybackId() : null)
                .thumbnailToken(playable ? tokenIssuer.issue(v.getMuxPlaybackId(), MuxPlaybackTokenIssuer.Audience.THUMBNAIL) : null)
                .build();
    }

    /**
     * Tổ tiên của thư mục trong cùng workspace, có bộ nhớ đệm — một mẻ di chuyển 200 mục thường chung phần lớn tổ tiên.
     * Hàng không tra được (khác workspace, đã purge) coi như hết chuỗi.
     */
    private final class FolderLookup {
        private final String workspaceId;
        private final Map<String, Optional<ReviewFolder>> cache = new HashMap<>();

        FolderLookup(String workspaceId, Collection<ReviewFolder> known) {
            this.workspaceId = workspaceId;
            known.forEach(f -> cache.put(f.getId(), Optional.of(f)));
        }

        Optional<ReviewFolder> get(String id) {
            Optional<ReviewFolder> hit = cache.get(id);
            if (hit == null) {
                hit = folderRepository.findById(id).filter(f -> workspaceId.equals(f.getWorkspaceId()));
                cache.put(id, hit);
            }
            return hit;
        }

        /** {@code startId} hoặc một tổ tiên của nó có nằm trong {@code ids} không. */
        boolean chainHitsAny(String startId, Set<String> ids) {
            String current = startId;
            int steps = 0;
            while (current != null) {
                if (ids.contains(current)) {
                    return true;
                }
                guardWalk(++steps, workspaceId);
                current = get(current).map(ReviewFolder::getParentId).orElse(null);
            }
            return false;
        }
    }

    private static ReviewExplorerMutationResponses.Moved moved(ReviewTrashItemType type, String id, int rowVersion) {
        return ReviewExplorerMutationResponses.Moved.builder().type(type).id(id).rowVersion(rowVersion).build();
    }

    private static Map<String, Long> countMap(List<Object[]> rows) {
        Map<String, Long> out = new HashMap<>();
        for (Object[] row : rows) {
            out.put((String) row[0], ((Number) row[1]).longValue());
        }
        return out;
    }

    static String normalizeName(String raw) {
        if (raw == null) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_INVALID);
        }
        String name = raw.trim();
        if (name.isEmpty() || name.length() > NAME_MAX || name.contains("/")) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_INVALID);
        }
        return name;
    }

    /** Q-RV-13 cho đường TẠO: " (2)"…" (999)", so không phân biệt hoa thường; cắt bớt gốc tên để vẫn ≤ 255 ký tự. */
    static String uniqueName(String base, Set<String> takenLower) {
        if (!takenLower.contains(lower(base))) {
            return base;
        }
        for (int i = 2; i <= MAX_NAME_SUFFIX; i++) {
            String suffix = " (" + i + ")";
            String stem = base.length() + suffix.length() > NAME_MAX ? base.substring(0, NAME_MAX - suffix.length()) : base;
            String candidate = stem + suffix;
            if (!takenLower.contains(lower(candidate))) {
                return candidate;
            }
        }
        throw new AppException(ErrorCode.REVIEW_FOLDER_NAME_CONFLICT);
    }

    /** Quy ước {@code ReviewFolderPathResolver}: gốc là {@code "/"}, con của gốc là {@code "/Tên"} (không {@code "//Tên"}). */
    private static String childPath(String parentPath, String name) {
        return parentPath.endsWith("/") ? parentPath + name : parentPath + "/" + name;
    }

    private static boolean isSystem(ReviewFolder folder) {
        return folder.getSystemKey() != null;
    }

    private static int orCurrent(Integer expected, int current) {
        return expected != null ? expected : current;
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
