package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.request.CreateReviewFolderRequest;
import xyz.hustlytasker.review.dto.request.GroupReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.MoveReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.RenameReviewFolderRequest;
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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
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
    private final Clock clock;

    // ================================================================================ G2 · cây

    @Override
    @Transactional(readOnly = true)
    public ReviewTreeResponse getTree(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        List<ReviewFolder> rows = folderRepository.findByWorkspaceIdAndDeletedAtIsNullOrderByNameAsc(
                workspaceId, Limit.of(TREE_CAP + 1));
        if (rows.size() > TREE_CAP) {
            throw new AppException(ErrorCode.REVIEW_TREE_TOO_LARGE);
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
                                .hasChildren(parents.contains(f.getId())).build())
                        .toList())
                .build();
    }

    // ================================================================================ G3 · tạo / chi tiết / đổi tên

    @Override
    @Transactional
    public ReviewFolderResponse createFolder(String callerUserId, CreateReviewFolderRequest request) {
        Workspace workspace = accessGuard.requireActiveWorkspaceAccess(callerUserId, request.getWorkspaceId(), WorkspaceRole.MEMBER);
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        String name = normalizeName(request.getName());
        String workspaceId = workspace.getId();

        // Gốc tạo trong transaction riêng (ReviewFolderWriter) nên dựng TRƯỚC khoá — cùng thứ tự hệ cũ "ensure root ngoài tx".
        String parentId = isBlank(request.getParentId())
                ? folderPathResolver.ensureRootFolder(workspaceId, callerUserId).getId()
                : request.getParentId();
        lockTree(workspaceId);
        ReviewFolder parent = requireLiveFolder(workspaceId, parentId);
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
    @Transactional(readOnly = true)
    public ReviewFolderDetailResponse getFolder(String callerUserId, String folderId) {
        ReviewFolder folder = loadLiveFolderForMember(callerUserId, folderId);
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
            workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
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

        List<String> containerIds = List.of(container.getId());
        return ReviewFolderChildrenResponse.builder()
                .folders(folders)
                .assets(toAssetResponses(ws, page))
                .summary(ReviewFolderChildrenResponse.Summary.builder()
                        .folderCount(countMap(folderRepository.countLiveChildrenByParent(ws, containerIds))
                                .getOrDefault(container.getId(), 0L))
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
        if (!callerUserId.equals(loaded.getCreatedById()) && !TaskAccessGuard.isAdmin(member.getRole())) {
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

    // ================================================================================ Chung

    private void lockTree(String workspaceId) {
        folderRepository.acquireAdvisoryLock(TREE_LOCK_PREFIX + workspaceId);
    }

    /** Vào theo id thư mục: không có / trong thùng rác / không phải thành viên ⇒ đúng một mã, kiểm quyền trước khi lộ gì. */
    private ReviewFolder loadLiveFolderForMember(String callerUserId, String folderId) {
        ReviewFolder folder = folderRepository.findByIdAndDeletedAtIsNull(folderId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND));
        try {
            workspaceAccessService.verifyAccess(callerUserId, folder.getWorkspaceId(), WorkspaceRole.MEMBER);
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
