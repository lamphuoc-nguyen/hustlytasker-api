package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.request.DeleteReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.RestoreReviewItemsRequest;
import xyz.hustlytasker.review.dto.request.ReviewTrashItemRef;
import xyz.hustlytasker.review.dto.request.ReviewTrashItemType;
import xyz.hustlytasker.review.dto.response.DeleteReviewItemsResponse;
import xyz.hustlytasker.review.dto.response.RestoreReviewItemsResponse;
import xyz.hustlytasker.review.dto.response.ReviewItemRef;
import xyz.hustlytasker.review.dto.response.ReviewTrashItemResponse;
import xyz.hustlytasker.review.dto.response.ReviewTrashListResponse;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.event.ReviewVersionReadyEvent;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.ReviewTrashService;
import xyz.hustlytasker.review.util.ClientLinkRevoker;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.review.util.ReviewAssetHeadPointer;
import xyz.hustlytasker.review.util.ReviewFolderPathResolver;
import xyz.hustlytasker.review.util.ReviewTrashCursor;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * P6 Giai đoạn E — xem javadoc {@link ReviewTrashService} cho phạm vi và những gì lane này KHÔNG làm.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewTrashServiceImpl implements ReviewTrashService {

    /** Trần một trang của {@code listTrash} — chặn client tự đặt {@code limit=100000}. */
    private static final int MAX_PAGE_SIZE = 100;
    private static final int DEFAULT_PAGE_SIZE = 50;

    /** Chặn một cây folder bệnh lý (hoặc một chu trình dữ liệu) làm BFS chạy vô hạn. */
    private static final int MAX_BFS_DEPTH = 100;

    private final ReviewFolderRepository folderRepository;
    private final ReviewAssetRepository assetRepository;
    private final ReviewVersionRepository versionRepository;
    private final ReviewAccessGuard reviewAccessGuard;
    private final ReviewFolderPathResolver folderPathResolver;
    private final WorkspaceAccessService workspaceAccessService;
    private final Clock clock;
    // F17 F: khôi phục từ thùng rác là đường vòng qua trần dung lượng (StorageUsagePort chỉ đếm file còn sống) —
    // bảng rule × path hàng "dung lượng × restore". deleteItems cố ý không gate: xoá là giải phóng.
    private final xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    private final xyz.hustlytasker.billing.service.QuotaService quotaService;
    /** RV H4 — luật head (quy ước 2 của H). */
    private final ReviewAssetHeadPointer headPointer;
    /** RV H4 — khôi phục version đưa head TIẾN lên ⇒ bridge {@code Q-RV-20}. */
    private final ApplicationEventPublisher eventPublisher;
    private final xyz.hustlytasker.review.util.EditorFileScope editorFileScope;
    // Spec v2 R5 / V7: a restored head the client has not seen kills the links that would show it, in this transaction.
    private final xyz.hustlytasker.review.util.ClientLinkRevoker clientLinkRevoker;

    // ─────────────────────────────────────────────────────────────────────── E1 · deleteItems

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public DeleteReviewItemsResponse deleteItems(String userId, DeleteReviewItemsRequest request) {
        String workspaceId = request.getWorkspaceId();
        // Editor scope: the explorer trash belongs to the Storage page, which editors only read.
        editorFileScope.requireWriter(userId, workspaceId);

        // E2 — `requireReviewAccess(workspaceId)`. Đường GHI ⇒ workspace phải còn ACTIVE, đúng ranh giới
        // ReviewAccessGuard đã vạch ở F08 F6 (đọc thì cho, ghi thì không).
        reviewAccessGuard.requireActiveWorkspaceAccess(userId, workspaceId, WorkspaceRole.MEMBER);

        Set<String> requestedFolderIds = idsOfType(request.getItems(), ReviewTrashItemType.FOLDER);
        Set<String> requestedAssetIds = idsOfType(request.getItems(), ReviewTrashItemType.ASSET);

        // ⚠️ Nạp có LỌC workspaceId ngay trong query, rồi đối chiếu SỐ LƯỢNG. Một id thuộc workspace khác
        // và một id bịa hoàn toàn phải trả về CÙNG một lỗi — javadoc ReviewAccessGuard, tầng "vào theo id
        // của tài nguyên review". Nếu chỉ nạp rồi bỏ qua cái không khớp thì API im lặng xoá một phần và
        // người gọi không bao giờ biết mục nào đã không được xử lý.
        List<ReviewFolder> rootFolders = requestedFolderIds.isEmpty()
                ? List.of()
                : folderRepository.findByWorkspaceIdAndIdIn(workspaceId, requestedFolderIds);
        List<ReviewAsset> rootAssets = requestedAssetIds.isEmpty()
                ? List.of()
                : assetRepository.findByWorkspaceIdAndIdIn(workspaceId, requestedAssetIds);

        if (rootFolders.size() != requestedFolderIds.size() || rootAssets.size() != requestedAssetIds.size()) {
            throw new AppException(ErrorCode.REVIEW_ACCESS_DENIED);
        }

        // ⚠️ P6-19 (tìm thấy khi build Giai đoạn F, vá ngược vào E) — thư mục HỆ THỐNG không bỏ vào thùng
        // rác được. `systemKey != null` hôm nay chỉ có đúng một loại: root của workspace
        // (`ReviewFolderPathResolver.rootSystemKey`). Bỏ nó vào thùng rác là một cái bẫy một chiều:
        // `ensureRootFolder` tra bằng `findBySystemKey`, câu đó KHÔNG lọc `deletedAt`, nên mọi upload sau
        // đó rơi vào một folder đã xoá — và không dựng lại được root mới vì `ReviewFolder_systemKey_key`
        // là UNIQUE TOÀN CỤC. Chỉ cần kiểm các folder NGƯỜI DÙNG CHỌN: root không bao giờ là hậu duệ của
        // ai, nên BFS không thể chạm tới nó từ dưới lên.
        rootFolders.stream()
                .filter(folder -> folder.getSystemKey() != null)
                .findFirst()
                .ifPresent(folder -> {
                    throw new AppException(ErrorCode.REVIEW_TRASH_SYSTEM_FOLDER);
                });

        // ── Gom subtree ────────────────────────────────────────────────────────────────────────────
        // Chỉ giữ hàng CÒN SỐNG. Hàng đã ở trong thùng rác bị loại ngay từ đây (lớp 1 của hợp đồng
        // idempotent; lớp 2 là `deletedAt IS NULL` trong mệnh đề WHERE của softDeleteBatch).
        Set<String> folderIds = rootFolders.stream()
                .filter(f -> f.getDeletedAt() == null)
                .map(ReviewFolder::getId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        collectDescendantFolders(workspaceId, folderIds);

        Set<String> assetIds = rootAssets.stream()
                .filter(a -> a.getDeletedAt() == null)
                .map(ReviewAsset::getId)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        // Asset nằm trong các folder sắp bị xoá — kể cả folder hậu duệ, nên phải chạy SAU khi BFS xong.
        List<ReviewAsset> assetsInFolders = folderIds.isEmpty()
                ? List.of()
                : assetRepository.findByWorkspaceIdAndFolderIdInAndDeletedAtIsNull(workspaceId, folderIds);
        assetsInFolders.forEach(a -> assetIds.add(a.getId()));

        // ── RV H4 (Q-RV-16) · version lẻ ───────────────────────────────────────────────────────────
        // SAU khi gom subtree: version của một asset (chọn thẳng hoặc nằm trong thư mục được chọn) đi theo cha.
        VersionPick pick = pickVersionsToTrash(workspaceId, request.getItems(), assetIds);
        pick.wholeAssets().forEach(a -> assetIds.add(a.getId()));

        List<ReviewVersion> versions = assetIds.isEmpty()
                ? List.of()
                : versionRepository.findByWorkspaceIdAndAssetIdInAndDeletedAtIsNull(workspaceId, assetIds);
        Set<String> versionIds = versions.stream()
                .map(ReviewVersion::getId)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        // ── Đóng dấu ───────────────────────────────────────────────────────────────────────────────
        // MỘT batchId cho cả lượt — Giai đoạn F khôi phục theo đúng khoá này (msg#20), không theo id lẻ.
        String batchId = UUID.randomUUID().toString();
        // D5 — now(clock), không now() trần: cutoff purge của F16 so với chính cột này, và test biên
        // phải dịch được đồng hồ. Cùng bài học P6-9.
        LocalDateTime now = LocalDateTime.now(clock);

        // Thứ tự: version → asset → folder, tức từ lá lên gốc. Không bắt buộc về mặt FK (đây là UPDATE,
        // không phải DELETE), nhưng giữ cùng chiều với "folders deepest-first" của nhánh purge để hai
        // đường không mô tả cùng một cây theo hai chiều ngược nhau.
        int versionCount = versionIds.isEmpty() ? 0
                : versionRepository.softDeleteBatch(workspaceId, versionIds, now, userId, batchId);
        int looseVersionCount = pick.versionIds().isEmpty() ? 0
                : versionRepository.softDeleteBatch(workspaceId, pick.versionIds(), now, userId, batchId);
        int assetCount = assetIds.isEmpty() ? 0
                : assetRepository.softDeleteBatch(workspaceId, assetIds, now, userId, batchId);
        int folderCount = folderIds.isEmpty() ? 0
                : folderRepository.softDeleteBatch(workspaceId, folderIds, now, userId, batchId);

        List<ReviewAsset> counterAssets = new ArrayList<>(rootAssets);
        counterAssets.addAll(pick.wholeAssets());
        decrementFolderCounters(assetIds, assetsInFolders, counterAssets, versions);
        pick.bytesByFolder().forEach((folderId, bytes) -> folderRepository.addToCounters(folderId, 0, -bytes));
        // Head nằm trong số version vừa xoá ⇒ trỏ lại TRƯỚC commit: trang khách đọc head, không được có khoảnh khắc asset
        // trống. Head chỉ LÙI về bản đã từng hiện ra ⇒ không bridge (quy ước 2 của H) — EXCEPT while the task is with the
        // client (R5, W3 fix): the head the client was sent is gone and an older cut, maybe never sent, would now be on
        // their link, approvable (V8). That is V7: the links go in this transaction, the listener takes the task back.
        List<ReviewVersionReadyEvent> reverted = new ArrayList<>();
        for (String assetId : pick.headAssetIds()) {
            ReviewAssetHeadPointer.HeadChange change = headPointer.repoint(workspaceId, assetId);
            if (change.changed()) {
                ClientLinkRevoker.MovedBack movedBack = clientLinkRevoker.revokeForMovedBackHead(workspaceId, assetId);
                if (movedBack.taskWithTheClient()) {
                    reverted.add(new ReviewVersionReadyEvent(workspaceId, assetId, change.toVersionId(), userId,
                            ReviewVersionReadyEvent.Cause.HEAD_REVERTED, movedBack.linksRevoked()));
                }
            }
        }
        // After every @Modifying above (F17-1: a later clearAutomatically would drop the unflushed event_publication row).
        reverted.forEach(eventPublisher::publishEvent);

        log.info("review.trash.deleted workspaceId={} batchId={} folders={} assets={} versions={} looseVersions={} by={}",
                workspaceId, batchId, folderCount, assetCount, versionCount, looseVersionCount, userId);

        return DeleteReviewItemsResponse.builder()
                .deleteBatchId(batchId)
                .folders(folderCount)
                .assets(assetCount)
                .versions(versionCount + looseVersionCount)
                .build();
    }

    /**
     * RV H4 — tách các VERSION người dùng chọn thành ba nhóm, dưới khoá hàng asset (theo {@code assetId} tăng dần — thứ tự khoá
     * cố định, quy ước 1 của H; cùng khoá mà upload F06 cầm khi cấp {@code versionNumber}):
     * <ul>
     *   <li>asset đi theo cha trong lượt này (chọn thẳng / trong thư mục được chọn) ⇒ bỏ qua;</li>
     *   <li>chọn HẾT version sống của asset ⇒ xoá cả asset ({@code wholeAssets}) — không để lại asset rỗng;</li>
     *   <li>còn lại ⇒ xoá lẻ ({@code versionIds}), trừ byte vào thư mục của asset, ghi nhận asset mất head.</li>
     * </ul>
     * Version đang chạy ({@link ReviewAssetHeadPointer#IN_FLIGHT}) ⇒ {@code 1330} cả lượt.
     */
    private VersionPick pickVersionsToTrash(String workspaceId, List<ReviewTrashItemRef> items, Set<String> assetIdsGoing) {
        Set<String> requested = idsOfType(items, ReviewTrashItemType.VERSION);
        if (requested.isEmpty()) {
            return new VersionPick(List.of(), Set.of(), Map.of(), List.of());
        }
        Map<String, String> assetIdByVersionId = new HashMap<>();
        for (Object[] row : versionRepository.findAssetIdsByWorkspaceIdAndIdIn(workspaceId, requested)) {
            assetIdByVersionId.put((String) row[0], (String) row[1]);
        }
        if (assetIdByVersionId.size() != requested.size()) {
            throw new AppException(ErrorCode.REVIEW_ACCESS_DENIED);
        }

        List<ReviewAsset> wholeAssets = new ArrayList<>();
        Set<String> versionIds = new LinkedHashSet<>();
        Map<String, Long> bytesByFolder = new HashMap<>();
        List<String> headAssetIds = new ArrayList<>();
        Set<String> lockOrder = new TreeSet<>(assetIdByVersionId.values());
        lockOrder.removeAll(assetIdsGoing);
        for (String assetId : lockOrder) {
            ReviewAsset asset = assetRepository.findAndLockById(assetId).orElse(null);
            if (asset == null || asset.getDeletedAt() != null) {
                continue;   // asset đã ở thùng rác ⇒ version của nó đã đi theo asset
            }
            List<ReviewVersion> live = versionRepository
                    .findByWorkspaceIdAndAssetIdAndDeletedAtIsNullOrderByVersionNumberDesc(workspaceId, assetId);
            List<ReviewVersion> chosen = live.stream().filter(v -> assetIdByVersionId.containsKey(v.getId())).toList();
            if (chosen.isEmpty()) {
                continue;   // đã ở thùng rác — idempotent như P6
            }
            if (chosen.stream().anyMatch(v -> ReviewAssetHeadPointer.IN_FLIGHT.contains(v.getPipelineStatus()))) {
                throw new AppException(ErrorCode.REVIEW_VERSION_BUSY);
            }
            if (chosen.size() == live.size()) {
                wholeAssets.add(asset);
                continue;
            }
            chosen.forEach(v -> versionIds.add(v.getId()));
            bytesByFolder.merge(asset.getFolderId(),
                    chosen.stream().mapToLong(v -> v.getSizeBytes() == null ? 0L : v.getSizeBytes()).sum(), Long::sum);
            if (chosen.stream().anyMatch(v -> v.getId().equals(asset.getCurrentVersionId()))) {
                headAssetIds.add(assetId);
            }
        }
        return new VersionPick(wholeAssets, versionIds, bytesByFolder, headAssetIds);
    }

    private record VersionPick(List<ReviewAsset> wholeAssets,
                               Set<String> versionIds,
                               Map<String, Long> bytesByFolder,
                               List<String> headAssetIds) {
    }

    /**
     * BFS xuống cây folder, mở rộng {@code folderIds} tại chỗ.
     *
     * <p>Theo {@code parentId}, KHÔNG theo {@code path} prefix — xem javadoc
     * {@code ReviewFolderRepository.findByWorkspaceIdAndParentIdInAndDeletedAtIsNull}.
     *
     * <p>{@code MAX_BFS_DEPTH} không phải một quy tắc nghiệp vụ: schema không có ràng buộc nào cấm
     * {@code parentId} tạo thành chu trình (không CHECK, không trigger), và một chu trình sẽ biến vòng
     * lặp này thành vô hạn trong một transaction đang giữ khoá. Chạm trần là dấu hiệu dữ liệu hỏng, nên
     * nó ném chứ không cắt bớt im lặng.
     */
    private void collectDescendantFolders(String workspaceId, Set<String> folderIds) {
        Set<String> frontier = new LinkedHashSet<>(folderIds);
        int depth = 0;
        while (!frontier.isEmpty()) {
            if (++depth > MAX_BFS_DEPTH) {
                log.error("review.trash.bfs_depth_exceeded workspaceId={} depth={} — nghi ngờ chu trình "
                        + "parentId trong ReviewFolder", workspaceId, depth);
                throw new AppException(ErrorCode.INTERNAL_SERVER_ERROR);
            }
            List<ReviewFolder> children =
                    folderRepository.findByWorkspaceIdAndParentIdInAndDeletedAtIsNull(workspaceId, frontier);
            Set<String> next = new LinkedHashSet<>();
            for (ReviewFolder child : children) {
                if (folderIds.add(child.getId())) {
                    next.add(child.getId());
                }
            }
            frontier = next;
        }
    }

    /**
     * Trả hai counter phi chuẩn hoá của folder về đúng nghĩa "các mục CÒN SỐNG".
     *
     * <p><b>Vì sao mục này tồn tại dù checklist E1 không nhắc:</b> {@code ReviewFolder.itemCount} và
     * {@code totalSizeBytes} được F06 CỘNG vào lúc upload
     * ({@code ReviewUploadServiceImpl.addToCounters}), và cho tới lượt này <b>không đường code nào TRỪ đi
     * — vì không đường code nào xoá được asset</b>. Giai đoạn E là đường xoá đầu tiên; không trừ ở đây thì
     * mọi folder có mục bị xoá sẽ hiển thị sai số vĩnh viễn, và đó là hồi quy do chính giai đoạn này tạo
     * ra chứ không phải nợ có sẵn.
     *
     * <p><b>Trừ cho MỌI asset vừa bị đóng dấu, kể cả asset nằm trong folder cũng đang bị xoá.</b> Bất
     * biến là "counter mô tả mục còn sống", và một folder trong thùng rác không có mục nào còn sống.
     * Khôi phục CỘNG LẠI đối xứng ở {@link #restoreFolderCounters} (RV H4 — trước đó không cộng: N31).
     *
     * <p>{@code totalSizeBytes} trừ tổng {@code sizeBytes} của <b>mọi</b> version, không chỉ version hiện
     * hành: F06 cộng {@code sizeBytes} mỗi lần upload một version mới ({@code itemDelta=0, sizeDelta=+n}),
     * nên cột này là tổng của cả lịch sử version.
     */
    private void decrementFolderCounters(Set<String> deletedAssetIds,
                                         List<ReviewAsset> assetsInFolders,
                                         List<ReviewAsset> rootAssets,
                                         List<ReviewVersion> versions) {
        if (deletedAssetIds.isEmpty()) {
            return;
        }
        Map<String, Long> sizeByAssetId = new HashMap<>();
        for (ReviewVersion version : versions) {
            sizeByAssetId.merge(version.getAssetId(),
                    version.getSizeBytes() == null ? 0L : version.getSizeBytes(), Long::sum);
        }

        // Gom folderId của từng asset vừa xoá — từ cả hai nguồn, khử trùng theo assetId.
        Map<String, String> folderByAssetId = new HashMap<>();
        for (ReviewAsset asset : assetsInFolders) {
            folderByAssetId.put(asset.getId(), asset.getFolderId());
        }
        for (ReviewAsset asset : rootAssets) {
            if (deletedAssetIds.contains(asset.getId())) {
                folderByAssetId.put(asset.getId(), asset.getFolderId());
            }
        }

        Map<String, int[]> itemDeltaByFolder = new HashMap<>();
        Map<String, long[]> sizeDeltaByFolder = new HashMap<>();
        for (Map.Entry<String, String> entry : folderByAssetId.entrySet()) {
            String folderId = entry.getValue();
            itemDeltaByFolder.computeIfAbsent(folderId, k -> new int[1])[0]++;
            sizeDeltaByFolder.computeIfAbsent(folderId, k -> new long[1])[0]
                    += sizeByAssetId.getOrDefault(entry.getKey(), 0L);
        }

        itemDeltaByFolder.forEach((folderId, items) -> folderRepository.addToCounters(
                folderId, -items[0], -sizeDeltaByFolder.get(folderId)[0]));
    }

    // ─────────────────────────────────────────────────────────────────────── F1 · restoreItems

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public RestoreReviewItemsResponse restoreItems(String userId, RestoreReviewItemsRequest request) {
        String workspaceId = request.getWorkspaceId();
        // Editor scope: the explorer trash belongs to the Storage page, which editors only read.
        editorFileScope.requireWriter(userId, workspaceId);

        // Khôi phục là đường GHI ⇒ workspace phải còn ACTIVE, cùng ranh giới với deleteItems.
        xyz.hustlytasker.tenant.entity.Workspace workspace =
                reviewAccessGuard.requireActiveWorkspaceAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        // F17 F: khoá ghi theo gói (GRACE/LOCKED không khôi phục được — thùng rác vẫn xem được).
        String billingProfileId = workspace.getProfileId();
        entitlementsService.assertWriteAllowed(billingProfileId);

        Set<String> requestedFolderIds = idsOfType(request.getItems(), ReviewTrashItemType.FOLDER);
        Set<String> requestedAssetIds = idsOfType(request.getItems(), ReviewTrashItemType.ASSET);
        Set<String> requestedVersionIds = idsOfType(request.getItems(), ReviewTrashItemType.VERSION);

        // Cùng phép đối chiếu số lượng của deleteItems: "của workspace khác" và "id bịa" phải không
        // phân biệt được, và không khôi phục một phần rồi im lặng.
        List<ReviewFolder> pickedFolders = requestedFolderIds.isEmpty()
                ? List.of()
                : folderRepository.findByWorkspaceIdAndIdIn(workspaceId, requestedFolderIds);
        List<ReviewAsset> pickedAssets = requestedAssetIds.isEmpty()
                ? List.of()
                : assetRepository.findByWorkspaceIdAndIdIn(workspaceId, requestedAssetIds);
        List<ReviewVersion> pickedVersions = requestedVersionIds.isEmpty()
                ? List.of()
                : versionRepository.findByWorkspaceIdAndIdIn(workspaceId, requestedVersionIds);
        if (pickedFolders.size() != requestedFolderIds.size() || pickedAssets.size() != requestedAssetIds.size()
                || pickedVersions.size() != requestedVersionIds.size()) {
            throw new AppException(ErrorCode.REVIEW_ACCESS_DENIED);
        }

        // ── Từ "vài mục người dùng chọn" sang "cả mẻ" (msg#20) ─────────────────────────────────────
        Set<String> batchIds = new LinkedHashSet<>();
        Set<String> looseFolderIds = new LinkedHashSet<>();
        Set<String> looseAssetIds = new LinkedHashSet<>();
        Set<String> looseVersionIds = new LinkedHashSet<>();
        for (ReviewFolder folder : pickedFolders) {
            if (folder.getDeletedAt() == null) {
                continue;                                   // đã sống — bỏ qua, hợp đồng idempotent
            }
            if (folder.getDeleteBatchId() == null) {
                looseFolderIds.add(folder.getId());          // dữ liệu hệ cũ, không có mẻ — xem repository
            } else {
                batchIds.add(folder.getDeleteBatchId());
            }
        }
        for (ReviewAsset asset : pickedAssets) {
            if (asset.getDeletedAt() == null) {
                continue;
            }
            if (asset.getDeleteBatchId() == null) {
                looseAssetIds.add(asset.getId());
            } else {
                batchIds.add(asset.getDeleteBatchId());
            }
        }
        for (ReviewVersion version : pickedVersions) {
            if (version.getDeletedAt() == null) {
                continue;
            }
            if (version.getDeleteBatchId() == null) {
                looseVersionIds.add(version.getId());
            } else {
                batchIds.add(version.getDeleteBatchId());
            }
        }

        List<ReviewFolder> folders = new ArrayList<>();
        List<ReviewAsset> assets = new ArrayList<>();
        List<ReviewVersion> versions = new ArrayList<>();
        if (!batchIds.isEmpty()) {
            folders.addAll(folderRepository
                    .findByWorkspaceIdAndDeleteBatchIdInAndDeletedAtIsNotNull(workspaceId, batchIds));
            assets.addAll(assetRepository
                    .findByWorkspaceIdAndDeleteBatchIdInAndDeletedAtIsNotNull(workspaceId, batchIds));
            versions.addAll(versionRepository
                    .findByWorkspaceIdAndDeleteBatchIdInAndDeletedAtIsNotNull(workspaceId, batchIds));
        }
        if (!looseFolderIds.isEmpty()) {
            folders.addAll(folderRepository
                    .findByWorkspaceIdAndIdInAndDeletedAtIsNotNull(workspaceId, looseFolderIds));
        }
        if (!looseAssetIds.isEmpty()) {
            assets.addAll(assetRepository
                    .findByWorkspaceIdAndIdInAndDeletedAtIsNotNull(workspaceId, looseAssetIds));
        }
        if (!looseVersionIds.isEmpty()) {
            versions.addAll(versionRepository
                    .findByWorkspaceIdAndIdInAndDeletedAtIsNotNull(workspaceId, looseVersionIds));
        }
        if (folders.isEmpty() && assets.isEmpty() && versions.isEmpty()) {
            return RestoreReviewItemsResponse.builder()
                    .restored(List.of()).movedToRoot(List.of()).versions(0).skipped(List.of()).build();
        }

        // ── RV H4 · version khôi phục LẺ cần asset của nó còn sống ─────────────────────────────────
        // "Lẻ" = asset của version không nằm trong lượt này. Asset đó đang ở thùng rác (xoá ở lượt khác) ⇒ 1336: sống lại một
        // version trong asset đã xoá là một hàng sống không ai nhìn thấy, và counter/head không có chỗ để cộng.
        Set<String> restoredAssetIds = assets.stream().map(ReviewAsset::getId).collect(Collectors.toSet());
        Set<String> looseVersionAssetIds = versions.stream()
                .map(ReviewVersion::getAssetId)
                .filter(assetId -> !restoredAssetIds.contains(assetId))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, ReviewAsset> looseVersionAssets = looseVersionAssetIds.isEmpty()
                ? Map.of()
                : assetRepository.findByWorkspaceIdAndIdIn(workspaceId, looseVersionAssetIds).stream()
                        .collect(Collectors.toMap(ReviewAsset::getId, a -> a, (a, b) -> a, LinkedHashMap::new));
        if (looseVersionAssets.size() != looseVersionAssetIds.size()
                || looseVersionAssets.values().stream().anyMatch(a -> a.getDeletedAt() != null)) {
            throw new AppException(ErrorCode.REVIEW_TRASH_VERSION_ASSET_DELETED);
        }

        Set<String> restoredFolderIds = folders.stream()
                .map(ReviewFolder::getId).collect(Collectors.toCollection(LinkedHashSet::new));

        // ── Quyết định chỗ đứng TRƯỚC khi gỡ dấu ───────────────────────────────────────────────────
        // Thứ tự này là hợp đồng: hai partial unique index của review chỉ soi hàng `deletedAt IS NULL`,
        // nên khoảnh khắc một hàng sống lại là khoảnh khắc nó bị kiểm trùng tên. Tính chỗ đứng cuối cùng
        // trước rồi mới UPDATE ⇒ ràng buộc được kiểm ĐÚNG MỘT LẦN, ở đúng vị trí thật.
        Map<String, ReviewFolder> parentsOutsideBatch = loadParentsOutsideBatch(
                workspaceId, folders, assets, restoredFolderIds);

        List<ReviewFolder> foldersToReHome = folders.stream()
                .filter(f -> f.getParentId() != null
                        && !restoredFolderIds.contains(f.getParentId())
                        && !isAlive(parentsOutsideBatch.get(f.getParentId())))
                .collect(Collectors.toCollection(ArrayList::new));
        List<ReviewAsset> assetsToReHome = assets.stream()
                .filter(a -> !restoredFolderIds.contains(a.getFolderId())
                        && !isAlive(parentsOutsideBatch.get(a.getFolderId())))
                .collect(Collectors.toCollection(ArrayList::new));

        // Chỉ chạm tới thư mục gốc khi THẬT SỰ cần: ensureRootFolder có thể TẠO row, và một lượt khôi
        // phục không có gì mồ côi thì không có lý do gì sinh hạ tầng mới.
        ReviewFolder root = (foldersToReHome.isEmpty() && assetsToReHome.isEmpty())
                ? null
                : folderPathResolver.ensureRootFolder(workspaceId, userId);

        // OC C8 (Q-OC-12 = Q6 = (b)): va tên được phát hiện ở ĐÂY, trước mọi UPDATE — lỗi unique giữa chừng làm hỏng cả
        // transaction PG nên không thể "thử rồi bỏ qua". Mục va chạm + cây con của nó rời khỏi mẻ; phần còn lại đi tiếp.
        List<RestoreReviewItemsResponse.SkippedItem> skipped =
                skipNameConflicts(workspaceId, folders, assets, versions, foldersToReHome, assetsToReHome, root);
        restoredFolderIds.retainAll(folders.stream().map(ReviewFolder::getId).collect(Collectors.toSet()));
        if (!skipped.isEmpty() && folders.isEmpty() && assets.isEmpty() && versions.isEmpty()) {
            // Không còn gì về được: một lỗi rõ ràng hữu ích hơn một 200 không làm gì (cùng luật "node gốc vẫn ném" của lane Client).
            throw new AppException(ErrorCode.REVIEW_TRASH_RESTORE_NAME_CONFLICT);
        }

        // F17 F: byte sắp sống lại = byte "đang vào" đối với trần dung lượng — kiểm TRƯỚC khi gỡ dấu, cùng phép cộng
        // null-safe của decrementFolderCounters. Có thể ném BILLING_STORAGE_CAP_EXCEEDED; chưa ghi gì nên không có gì để rollback.
        // OC C1 (N51): version FAILED không nằm trong SUM hạn mức ⇒ khôi phục nó cũng không "đang vào" byte nào.
        long restoredBytes = versions.stream()
                .filter(v -> v.getPipelineStatus() != ReviewPipelineStatus.FAILED)
                .mapToLong(v -> v.getSizeBytes() == null ? 0L : v.getSizeBytes()).sum();
        quotaService.assertCanStore(billingProfileId, restoredBytes);

        try {
            int restoredVersions = versions.isEmpty() ? 0
                    : versionRepository.restoreBatch(workspaceId, idsOf(versions, ReviewVersion::getId));
            if (!assets.isEmpty()) {
                assetRepository.restoreBatch(workspaceId, idsOf(assets, ReviewAsset::getId));
            }
            if (!folders.isEmpty()) {
                folderRepository.restoreBatch(workspaceId, idsOf(folders, ReviewFolder::getId));
            }

            reHome(workspaceId, root, foldersToReHome, assetsToReHome, folders, restoredFolderIds);
            restoreFolderCounters(assets, assetsToReHome, root, versions, looseVersionAssets);

            // RV H4: head của asset có version sống lại lẻ theo luật chung. Head TIẾN lên bản số lớn hơn = nội dung khách chưa
            // thấy qua link đang cầm ⇒ bridge như ảnh/video READY (Q-RV-20). Gom sự kiện, phát SAU mọi @Modifying: câu bulk
            // clearAutomatically chạy sau một publish sẽ xoá bản ghi event_publication chưa flush (bài học F17-1).
            //
            // RV-31: asset khôi phục NGUYÊN cũng chạy luật — video READY trong lúc asset nằm thùng rác không được trỏ head
            // (applyReady, D-RV-4), nên đây là lượt nó lên head và khách phải mất link cũ. Ca thường head đã đúng luật ⇒ no-op.
            // Hàng asset này vừa bị restoreBatch UPDATE nên transaction đã giữ khoá của nó.
            Set<String> headAssetIds = assets.stream()
                    .map(ReviewAsset::getId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            headAssetIds.addAll(looseVersionAssets.keySet());
            List<ReviewVersionReadyEvent> bridges = new ArrayList<>();
            for (String assetId : headAssetIds) {
                ReviewAssetHeadPointer.HeadChange change = headPointer.repoint(workspaceId, assetId);
                if (change.forward()) {
                    // §9.2: a restore is the admin's act, not the editor's submission — the listener runs V7 only.
                    int linksRevoked = clientLinkRevoker.revokeForNewHead(workspaceId, assetId);
                    bridges.add(new ReviewVersionReadyEvent(workspaceId, assetId, change.toVersionId(), change.toUploaderId(),
                            ReviewVersionReadyEvent.Cause.HEAD_RESTORED, linksRevoked));
                }
            }
            bridges.forEach(eventPublisher::publishEvent);

            List<ReviewItemRef> restored = new ArrayList<>();
            folders.forEach(f -> restored.add(
                    ReviewItemRef.builder().type(ReviewTrashItemType.FOLDER).id(f.getId()).name(f.getName()).build()));
            assets.forEach(a -> restored.add(
                    ReviewItemRef.builder().type(ReviewTrashItemType.ASSET).id(a.getId()).name(a.getName()).build()));
            versions.stream()
                    .filter(v -> looseVersionAssets.containsKey(v.getAssetId()))
                    .forEach(v -> restored.add(ReviewItemRef.builder()
                            .type(ReviewTrashItemType.VERSION).id(v.getId()).name(v.getFileName()).build()));

            List<ReviewItemRef> movedToRoot = new ArrayList<>();
            foldersToReHome.forEach(f -> movedToRoot.add(
                    ReviewItemRef.builder().type(ReviewTrashItemType.FOLDER).id(f.getId()).name(f.getName()).build()));
            assetsToReHome.forEach(a -> movedToRoot.add(
                    ReviewItemRef.builder().type(ReviewTrashItemType.ASSET).id(a.getId()).name(a.getName()).build()));

            log.info("review.trash.restored workspaceId={} folders={} assets={} versions={} movedToRoot={} bridges={} by={}",
                    workspaceId, folders.size(), assets.size(), restoredVersions, movedToRoot.size(), bridges.size(), userId);

            return RestoreReviewItemsResponse.builder()
                    .restored(restored).movedToRoot(movedToRoot).versions(restoredVersions).skipped(skipped).build();
        } catch (DataIntegrityViolationException e) {
            // `review_folder_name_per_parent` (V1:3630) / `review_asset_name_per_folder` (V1:3623). OC C8 đã lọc va tên ở
            // skipNameConflicts; tới được đây chỉ còn đua (ai đó tạo đúng tên đó giữa lúc kiểm và lúc ghi) hoặc lower() của PG
            // khác Locale.ROOT với ký tự hiếm ⇒ hỏng cả lượt như trước C8, rollback sạch.
            throw new AppException(ErrorCode.REVIEW_TRASH_RESTORE_NAME_CONFLICT);
        }
    }

    /**
     * <b>OC C8 (Q-OC-12 = Q6 = (b))</b> — gỡ khỏi mẻ khôi phục mọi mục sẽ va một trong hai partial unique index
     * ({@code review_folder_name_per_parent}: ({@code parentId}, lower(name)) khi {@code parentId} có; {@code
     * review_asset_name_per_folder}: ({@code folderId}, lower(name))) ở CHỖ ĐỨNG CUỐI (gốc nếu re-home). Hai luật của lane Client
     * ({@code RestoreClientResponse}): không chọn hộ bên thắng giữa hai mục cùng lượt; bỏ thư mục thì bỏ cả cây con trong mẻ
     * (asset trong đó, version của asset). Sửa TẠI CHỖ các danh sách truyền vào.
     */
    private List<RestoreReviewItemsResponse.SkippedItem> skipNameConflicts(String workspaceId,
                                                                          List<ReviewFolder> folders,
                                                                          List<ReviewAsset> assets,
                                                                          List<ReviewVersion> versions,
                                                                          List<ReviewFolder> foldersToReHome,
                                                                          List<ReviewAsset> assetsToReHome,
                                                                          ReviewFolder root) {
        Set<String> reHomedFolders = foldersToReHome.stream().map(ReviewFolder::getId).collect(Collectors.toSet());
        Set<String> reHomedAssets = assetsToReHome.stream().map(ReviewAsset::getId).collect(Collectors.toSet());
        Map<String, String> parentOf = new HashMap<>();
        folders.forEach(f -> parentOf.put(f.getId(), reHomedFolders.contains(f.getId()) ? root.getId() : f.getParentId()));
        Map<String, String> folderOf = new HashMap<>();
        assets.forEach(a -> folderOf.put(a.getId(), reHomedAssets.contains(a.getId()) ? root.getId() : a.getFolderId()));

        Set<String> parentIds = parentOf.values().stream().filter(Objects::nonNull).collect(Collectors.toSet());
        Set<String> liveFolderKeys = parentIds.isEmpty() ? Set.of()
                : folderRepository.findByWorkspaceIdAndParentIdInAndDeletedAtIsNull(workspaceId, parentIds).stream()
                        .map(f -> nameKey(f.getParentId(), f.getName())).collect(Collectors.toSet());
        Set<String> assetFolderIds = new HashSet<>(folderOf.values());
        Set<String> liveAssetKeys = assetFolderIds.isEmpty() ? Set.of()
                : assetRepository.findByWorkspaceIdAndFolderIdInAndDeletedAtIsNull(workspaceId, assetFolderIds).stream()
                        .map(a -> nameKey(a.getFolderId(), a.getName())).collect(Collectors.toSet());

        Map<String, Long> folderKeyCount = folders.stream()
                .filter(f -> parentOf.get(f.getId()) != null)
                .collect(Collectors.groupingBy(f -> nameKey(parentOf.get(f.getId()), f.getName()), Collectors.counting()));
        Map<String, Long> assetKeyCount = assets.stream()
                .collect(Collectors.groupingBy(a -> nameKey(folderOf.get(a.getId()), a.getName()), Collectors.counting()));

        Map<String, RestoreReviewItemsResponse.SkipReason> skippedFolders = new LinkedHashMap<>();
        for (ReviewFolder folder : folders) {
            String parent = parentOf.get(folder.getId());
            if (parent == null) {
                continue;   // thư mục cấp đỉnh — index không ràng buộc parentId NULL
            }
            String key = nameKey(parent, folder.getName());
            if (liveFolderKeys.contains(key)) {
                skippedFolders.put(folder.getId(), RestoreReviewItemsResponse.SkipReason.DUPLICATE_NAME_WITH_LIVE);
            } else if (folderKeyCount.get(key) > 1) {
                skippedFolders.put(folder.getId(), RestoreReviewItemsResponse.SkipReason.DUPLICATE_NAME_WITHIN_RESTORE);
            }
        }
        boolean grew = !skippedFolders.isEmpty();
        while (grew) {                                   // lan xuống cây con trong mẻ tới điểm dừng
            grew = false;
            for (ReviewFolder folder : folders) {
                if (!skippedFolders.containsKey(folder.getId()) && skippedFolders.containsKey(parentOf.get(folder.getId()))) {
                    skippedFolders.put(folder.getId(), RestoreReviewItemsResponse.SkipReason.PARENT_SKIPPED);
                    grew = true;
                }
            }
        }
        Map<String, RestoreReviewItemsResponse.SkipReason> skippedAssets = new LinkedHashMap<>();
        for (ReviewAsset asset : assets) {
            String folderId = folderOf.get(asset.getId());
            String key = nameKey(folderId, asset.getName());
            if (skippedFolders.containsKey(folderId)) {
                skippedAssets.put(asset.getId(), RestoreReviewItemsResponse.SkipReason.PARENT_SKIPPED);
            } else if (liveAssetKeys.contains(key)) {
                skippedAssets.put(asset.getId(), RestoreReviewItemsResponse.SkipReason.DUPLICATE_NAME_WITH_LIVE);
            } else if (assetKeyCount.get(key) > 1) {
                skippedAssets.put(asset.getId(), RestoreReviewItemsResponse.SkipReason.DUPLICATE_NAME_WITHIN_RESTORE);
            }
        }
        if (skippedFolders.isEmpty() && skippedAssets.isEmpty()) {
            return List.of();
        }

        List<RestoreReviewItemsResponse.SkippedItem> skipped = new ArrayList<>();
        folders.stream().filter(f -> skippedFolders.containsKey(f.getId())).forEach(f -> skipped.add(
                new RestoreReviewItemsResponse.SkippedItem(ReviewTrashItemType.FOLDER, f.getId(), f.getName(),
                        skippedFolders.get(f.getId()))));
        assets.stream().filter(a -> skippedAssets.containsKey(a.getId())).forEach(a -> skipped.add(
                new RestoreReviewItemsResponse.SkippedItem(ReviewTrashItemType.ASSET, a.getId(), a.getName(),
                        skippedAssets.get(a.getId()))));

        folders.removeIf(f -> skippedFolders.containsKey(f.getId()));
        foldersToReHome.removeIf(f -> skippedFolders.containsKey(f.getId()));
        assets.removeIf(a -> skippedAssets.containsKey(a.getId()));
        assetsToReHome.removeIf(a -> skippedAssets.containsKey(a.getId()));
        versions.removeIf(v -> skippedAssets.containsKey(v.getAssetId()));
        return skipped;
    }

    /** Khoá so tên của hai partial unique index: (cha, lower(name)). */
    private static String nameKey(String parentId, String name) {
        return parentId + "/" + (name == null ? "" : name.toLowerCase(Locale.ROOT));
    }

    /**
     * RV H4 — vá {@code N31}/{@code RV-25}: P6 trừ counter lúc xoá ({@link #decrementFolderCounters}) mà không cộng lại lúc
     * khôi phục, nên mọi thư mục từng có mục khôi phục thiếu số vĩnh viễn (G né bằng cách tính sống ở API). Đối xứng: +1 mỗi
     * asset sống lại vào thư mục CUỐI CÙNG của nó (gốc nếu vừa re-home), + byte các version sống lại của nó; version khôi phục
     * lẻ chỉ cộng byte vào thư mục của asset.
     */
    private void restoreFolderCounters(List<ReviewAsset> assets,
                                       List<ReviewAsset> assetsToReHome,
                                       ReviewFolder root,
                                       List<ReviewVersion> versions,
                                       Map<String, ReviewAsset> looseVersionAssets) {
        Map<String, Long> bytesByAssetId = new HashMap<>();
        versions.forEach(v -> bytesByAssetId.merge(v.getAssetId(), v.getSizeBytes() == null ? 0L : v.getSizeBytes(), Long::sum));
        Set<String> reHomed = assetsToReHome.stream().map(ReviewAsset::getId).collect(Collectors.toSet());

        Map<String, int[]> itemsByFolder = new HashMap<>();
        Map<String, long[]> bytesByFolder = new HashMap<>();
        for (ReviewAsset asset : assets) {
            String folderId = reHomed.contains(asset.getId()) ? root.getId() : asset.getFolderId();
            itemsByFolder.computeIfAbsent(folderId, k -> new int[1])[0]++;
            bytesByFolder.computeIfAbsent(folderId, k -> new long[1])[0] += bytesByAssetId.getOrDefault(asset.getId(), 0L);
        }
        for (ReviewAsset asset : looseVersionAssets.values()) {
            bytesByFolder.computeIfAbsent(asset.getFolderId(), k -> new long[1])[0]
                    += bytesByAssetId.getOrDefault(asset.getId(), 0L);
        }
        bytesByFolder.forEach((folderId, bytes) -> folderRepository.addToCounters(
                folderId, itemsByFolder.getOrDefault(folderId, new int[1])[0], bytes[0]));
    }

    /**
     * Nạp MỌI cha nằm ngoài mẻ (một câu cho folder-cha, không N+1), để biết cái nào còn sống.
     *
     * <p>⚠️ "Cha đã mất" trong schema này <b>chỉ có thể</b> nghĩa là <i>cha vẫn còn hàng nhưng đang trong
     * thùng rác</i>. Cả {@code ReviewFolder_parentId_fkey} lẫn {@code ReviewAsset_folderId_fkey} đều là
     * {@code ON DELETE RESTRICT} (V1:4382 / V1:4350), nên DB TỪ CHỐI xoá cứng một folder còn con — nhánh
     * "hàng cha biến mất" mà kế hoạch F5 mô tả là không dựng được. Xem {@code P6-20}. Dù vậy
     * {@code isAlive(null)} vẫn trả {@code false}: một cha không tra được thì cũng không phải chỗ để đưa
     * mục về.
     */
    private Map<String, ReviewFolder> loadParentsOutsideBatch(String workspaceId,
                                                              List<ReviewFolder> folders,
                                                              List<ReviewAsset> assets,
                                                              Set<String> restoredFolderIds) {
        Set<String> parentIds = new HashSet<>();
        folders.forEach(f -> {
            if (f.getParentId() != null && !restoredFolderIds.contains(f.getParentId())) {
                parentIds.add(f.getParentId());
            }
        });
        assets.forEach(a -> {
            if (!restoredFolderIds.contains(a.getFolderId())) {
                parentIds.add(a.getFolderId());
            }
        });
        return parentIds.isEmpty()
                ? Map.of()
                : folderRepository.findByWorkspaceIdAndIdIn(workspaceId, parentIds).stream()
                        .collect(Collectors.toMap(ReviewFolder::getId, f -> f));
    }

    /**
     * F2 + F4 — đưa mục mồ côi về thư mục gốc, rồi viết lại {@code path}/{@code depth} cho cả cây con.
     *
     * <p>Hậu duệ <b>không</b> được đánh {@code orphanedFromPurge}: chúng không mất cha, cha chúng chỉ
     * dọn nhà. Trộn hai thứ đó lại sẽ làm cột ấy mất nghĩa với chính người đi đọc nó sau này.
     */
    private void reHome(String workspaceId,
                        ReviewFolder root,
                        List<ReviewFolder> foldersToReHome,
                        List<ReviewAsset> assetsToReHome,
                        List<ReviewFolder> allRestoredFolders,
                        Set<String> restoredFolderIds) {
        if (root == null) {
            return;
        }
        // Con của từng folder, chỉ trong phạm vi mẻ — đủ để đi xuống mà không query thêm.
        Map<String, List<ReviewFolder>> childrenByParent = new HashMap<>();
        for (ReviewFolder folder : allRestoredFolders) {
            if (folder.getParentId() != null && restoredFolderIds.contains(folder.getParentId())) {
                childrenByParent.computeIfAbsent(folder.getParentId(), k -> new ArrayList<>()).add(folder);
            }
        }

        for (ReviewFolder orphan : foldersToReHome) {
            String newPath = childPath(root.getPath(), orphan.getName());
            int newDepth = root.getDepth() + 1;
            folderRepository.reHomeToRoot(workspaceId, orphan.getId(), root.getId(), newPath, newDepth);
            rewriteDescendantPaths(workspaceId, childrenByParent, orphan.getId(), newPath, newDepth);
        }
        for (ReviewAsset orphan : assetsToReHome) {
            assetRepository.reHomeToRoot(workspaceId, orphan.getId(), root.getId());
        }
    }

    /** Đi xuống theo con-trong-mẻ. Cây folder hữu hạn và không có chu trình hợp lệ, nên đệ quy dừng. */
    private void rewriteDescendantPaths(String workspaceId,
                                        Map<String, List<ReviewFolder>> childrenByParent,
                                        String parentId,
                                        String parentPath,
                                        int parentDepth) {
        for (ReviewFolder child : childrenByParent.getOrDefault(parentId, List.of())) {
            String path = childPath(parentPath, child.getName());
            int depth = parentDepth + 1;
            folderRepository.rewritePath(workspaceId, child.getId(), path, depth);
            rewriteDescendantPaths(workspaceId, childrenByParent, child.getId(), path, depth);
        }
    }

    /**
     * Nối {@code path} theo đúng quy ước {@code ReviewFolderPathResolver}: root là {@code "/"}, và folder
     * ngay dưới root là {@code "/Tên"} — <b>không</b> {@code "//Tên"}. Đây là lý do có nhánh
     * {@code endsWith("/")}, không phải để cho đẹp.
     */
    private static String childPath(String parentPath, String name) {
        return parentPath.endsWith("/") ? parentPath + name : parentPath + "/" + name;
    }

    private static <T> List<String> idsOf(List<T> rows, java.util.function.Function<T, String> id) {
        return rows.stream().map(id).toList();
    }

    // ─────────────────────────────────────────────────────────────────────── E3 · listTrash

    @Override
    @Transactional(readOnly = true)
    public ReviewTrashListResponse listTrash(String userId, String workspaceId, String cursor, int limit) {
        // Đường ĐỌC: chỉ kiểm tư cách thành viên, KHÔNG đòi workspace còn ACTIVE — xem javadoc
        // ReviewTrashService.listTrash và ReviewAccessGuard.requireActiveWorkspace.
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);
        // Editor scope: the explorer trash belongs to the Storage page, which editors only read.
        editorFileScope.requireWriter(userId, workspaceId);

        int pageSize = limit <= 0 ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);
        // +1 để biết CÒN trang sau hay không mà không phải đếm tổng.
        Limit fetch = Limit.of(pageSize + 1);

        List<ReviewFolder> folders;
        List<ReviewAsset> assets;
        List<ReviewVersion> versions;
        if (cursor == null || cursor.isBlank()) {
            folders = folderRepository.findTrashFirstPage(workspaceId, fetch);
            assets = assetRepository.findTrashFirstPage(workspaceId, fetch);
            versions = versionRepository.findTrashFirstPage(workspaceId, fetch);
        } else {
            ReviewTrashCursor.Position at = ReviewTrashCursor.decode(cursor);
            folders = folderRepository.findTrashAfter(workspaceId, at.deletedAt(), at.id(), fetch);
            assets = assetRepository.findTrashAfter(workspaceId, at.deletedAt(), at.id(), fetch);
            versions = versionRepository.findTrashAfter(workspaceId, at.deletedAt(), at.id(), fetch);
        }

        // ⚠️ Trộn các bảng thành MỘT thứ tự tổng. Mỗi bảng đã được DB sắp đúng và cắt ở pageSize+1, nên
        // lấy pageSize phần tử đầu của phần trộn là ĐÚNG: mọi hàng bị bỏ lại đều đứng sau hàng cuối cùng
        // được lấy, ở mọi bảng. Đây là lý do phải fetch pageSize+1 từ TỪNG bảng chứ không chia đều.
        List<Row> merged = new ArrayList<>(folders.size() + assets.size() + versions.size());
        folders.forEach(f -> merged.add(new Row(f.getDeletedAt(), f.getId(), f, null, null)));
        assets.forEach(a -> merged.add(new Row(a.getDeletedAt(), a.getId(), null, a, null)));
        versions.forEach(v -> merged.add(new Row(v.getDeletedAt(), v.getId(), null, null, v)));
        merged.sort(Comparator.comparing(Row::deletedAt).thenComparing(Row::id).reversed());

        boolean hasMore = merged.size() > pageSize;
        List<Row> page = hasMore ? merged.subList(0, pageSize) : merged;

        List<ReviewTrashItemResponse> items = toResponses(workspaceId, page);
        String nextCursor = null;
        if (hasMore && !page.isEmpty()) {
            Row last = page.get(page.size() - 1);
            nextCursor = ReviewTrashCursor.encode(last.deletedAt(), last.id());
        }
        return ReviewTrashListResponse.builder().items(items).nextCursor(nextCursor).build();
    }

    /** Một dòng trước khi được ánh xạ sang DTO — đúng một trong ba trường entity có giá trị. */
    private record Row(LocalDateTime deletedAt, String id, ReviewFolder folder, ReviewAsset asset, ReviewVersion version) {
    }

    /**
     * Ánh xạ sang DTO, kèm {@code parentAlive}.
     *
     * <p>{@code parentAlive} nạp bằng MỘT câu cho cả trang (nạp mọi folder cha rồi tra map), không phải
     * một câu cho mỗi dòng — trang tối đa 100 dòng và N+1 ở đây là 100 round-trip cho một màn danh sách.
     * Dòng VERSION (RV H4) nạp asset của nó bằng một câu nữa, rồi thư mục của asset vào cùng câu thư mục cha.
     */
    private List<ReviewTrashItemResponse> toResponses(String workspaceId, List<Row> page) {
        Set<String> versionAssetIds = new HashSet<>();
        page.forEach(row -> {
            if (row.version() != null) {
                versionAssetIds.add(row.version().getAssetId());
            }
        });
        Map<String, ReviewAsset> versionAssets = versionAssetIds.isEmpty()
                ? Map.of()
                : assetRepository.findByWorkspaceIdAndIdIn(workspaceId, versionAssetIds).stream()
                        .collect(Collectors.toMap(ReviewAsset::getId, a -> a));

        Set<String> parentIds = new HashSet<>();
        for (Row row : page) {
            if (row.folder() != null && row.folder().getParentId() != null) {
                parentIds.add(row.folder().getParentId());
            } else if (row.asset() != null) {
                parentIds.add(row.asset().getFolderId());
            }
        }
        versionAssets.values().forEach(a -> parentIds.add(a.getFolderId()));
        Map<String, ReviewFolder> parents = parentIds.isEmpty()
                ? Map.of()
                : folderRepository.findByWorkspaceIdAndIdIn(workspaceId, parentIds).stream()
                        .collect(Collectors.toMap(ReviewFolder::getId, f -> f));

        List<ReviewTrashItemResponse> out = new ArrayList<>(page.size());
        for (Row row : page) {
            if (row.folder() != null) {
                ReviewFolder folder = row.folder();
                out.add(ReviewTrashItemResponse.builder()
                        .type(ReviewTrashItemType.FOLDER)
                        .id(folder.getId())
                        .name(folder.getName())
                        .parentId(folder.getParentId())
                        // Folder gốc không có cha ⇒ không có gì để mất ⇒ luôn "cha còn sống".
                        .parentAlive(folder.getParentId() == null || isAlive(parents.get(folder.getParentId())))
                        .path(folder.getPath())
                        .deletedAt(folder.getDeletedAt())
                        .deletedById(folder.getDeletedById())
                        .deleteBatchId(folder.getDeleteBatchId())
                        .build());
            } else if (row.asset() != null) {
                ReviewAsset asset = row.asset();
                ReviewFolder parent = parents.get(asset.getFolderId());
                out.add(ReviewTrashItemResponse.builder()
                        .type(ReviewTrashItemType.ASSET)
                        .id(asset.getId())
                        .name(asset.getName())
                        .parentId(asset.getFolderId())
                        .parentAlive(isAlive(parent))
                        .path(parent == null ? null : parent.getPath())
                        .deletedAt(asset.getDeletedAt())
                        .deletedById(asset.getDeletedById())
                        .deleteBatchId(asset.getDeleteBatchId())
                        .build());
            } else {
                ReviewVersion version = row.version();
                ReviewAsset asset = versionAssets.get(version.getAssetId());
                ReviewFolder folder = asset == null ? null : parents.get(asset.getFolderId());
                out.add(ReviewTrashItemResponse.builder()
                        .type(ReviewTrashItemType.VERSION)
                        .id(version.getId())
                        .name(version.getFileName())
                        .parentId(version.getAssetId())
                        .parentAlive(asset != null && asset.getDeletedAt() == null)
                        .path(folder == null ? null : folder.getPath())
                        .deletedAt(version.getDeletedAt())
                        .deletedById(version.getDeletedById())
                        .deleteBatchId(version.getDeleteBatchId())
                        .assetId(version.getAssetId())
                        .versionNumber(version.getVersionNumber())
                        .build());
            }
        }
        return out;
    }

    /** Cha đã bị purge cứng (không còn hàng) cũng là "không còn sống" — đúng ca mà F2 phải re-home. */
    private static boolean isAlive(ReviewFolder parent) {
        return parent != null && parent.getDeletedAt() == null;
    }

    private static Set<String> idsOfType(List<ReviewTrashItemRef> items, ReviewTrashItemType type) {
        return items.stream()
                .filter(item -> item.getType() == type)
                .map(ReviewTrashItemRef::getId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
