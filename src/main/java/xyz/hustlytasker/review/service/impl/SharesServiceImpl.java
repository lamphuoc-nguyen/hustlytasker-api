package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.dto.response.ShareLinkResponse;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.SharesService;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.Workspace;

import java.util.UUID;

/**
 * F07 C2 message #27-29 ({@code getOrCreatePrimaryShareForAsset} + advisory lock) và RV C5 "Copy link khách".
 *
 * <p>{@code getOrCreatePrimaryShareForAsset} chạy dưới {@code REQUIRES_NEW}: {@code TaskSyncServiceImpl} gọi nó từ
 * một {@code @TransactionalEventListener(AFTER_COMMIT)}, tức là KHÔNG có transaction cha nào để join.
 */
@Service
@RequiredArgsConstructor
public class SharesServiceImpl implements SharesService {

    private static final String LOCK_KEY_PREFIX = "review:share:";
    static final String PRIMARY_SHARE_NAME = "CLIENT_BOARD";

    private final ShareLinkRepository shareLinkRepository;
    private final ShareLinkItemRepository shareLinkItemRepository;
    private final ReviewAssetRepository assetRepository;
    private final TaskRepository taskRepository;
    private final ReviewAccessGuard accessGuard;
    private final EntitlementsService entitlementsService;
    private final ReviewProperties reviewProperties;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ShareLink getOrCreatePrimaryShareForAsset(String workspaceId, String taskId, String assetId, String actorUserId) {
        shareLinkRepository.acquireAdvisoryLock(LOCK_KEY_PREFIX + taskId);
        ShareLink share = shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(taskId, PRIMARY_SHARE_NAME)
                .orElseGet(() -> shareLinkRepository.save(ShareLink.builder()
                        .slug(UUID.randomUUID().toString())
                        .workspaceId(workspaceId)
                        .taskId(taskId)
                        .name(PRIMARY_SHARE_NAME)
                        .createdById(actorUserId)
                        .build()));
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), share.getId(), assetId);
        return share;
    }

    /**
     * Thứ tự guard của {@code TaskSyncServiceImpl.loadAssetTaskContext}: asset sống + thành viên (một mã cho cả hai) →
     * asset có task → task chưa lưu trữ → workspace ACTIVE + khoá ghi theo gói (link mới là một lần ghi).
     *
     * <p>Gọi {@link #getOrCreatePrimaryShareForAsset} từ bên trong class: proxy không chen vào nên nó chạy trong
     * transaction này thay vì {@code REQUIRES_NEW} — advisory lock vẫn giữ tới hết transaction, đúng thứ cần.
     */
    @Override
    @Transactional
    public ShareLinkResponse getOrCreateClientBoardForAsset(String callerUserId, String assetId) {
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        accessGuard.requireVersionAccess(callerUserId, asset.getWorkspaceId());
        if (asset.getTaskId() == null) {
            throw new AppException(ErrorCode.REVIEW_ASSET_HAS_NO_TASK);
        }
        Task task = taskRepository.findByIdAndWorkspaceId(asset.getTaskId(), asset.getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ASSET_HAS_NO_TASK));
        if (Boolean.TRUE.equals(task.getIsArchived())) {
            throw new AppException(ErrorCode.REVIEW_TASK_ARCHIVED);
        }
        Workspace workspace = accessGuard.requireActiveWorkspace(asset.getWorkspaceId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        ShareLink share = getOrCreatePrimaryShareForAsset(asset.getWorkspaceId(), task.getId(), assetId, callerUserId);
        return ShareLinkResponse.fromEntity(share, reviewProperties.getClientPortalBaseUrl());
    }
}
