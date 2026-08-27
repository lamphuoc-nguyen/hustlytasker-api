package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.SharesService;

import java.util.UUID;

/**
 * F07 C2 message #27-29: {@code getOrCreatePrimaryShareForAsset} + advisory lock.
 *
 * <p>Chạy dưới {@code REQUIRES_NEW} (luôn luôn — không phụ thuộc transaction gọi tới đây có tồn tại
 * hay không): {@code TaskSyncServiceImpl} gọi method này từ một
 * {@code @TransactionalEventListener(AFTER_COMMIT)}, tức là KHÔNG có transaction cha nào để join —
 * annotation ở đây chỉ để tường minh, không đổi hành vi runtime, nhưng chốt ý định rõ ràng nếu sau
 * này có caller khác gọi từ giữa một transaction đang mở.
 */
@Service
@RequiredArgsConstructor
public class SharesServiceImpl implements SharesService {

    /** Tiền tố khoá advisory — xem lý do ở {@code ShareLinkRepository.acquireAdvisoryLock}. */
    private static final String LOCK_KEY_PREFIX = "review:share:";
    static final String PRIMARY_SHARE_NAME = "CLIENT_BOARD";

    private final ShareLinkRepository shareLinkRepository;
    private final ShareLinkItemRepository shareLinkItemRepository;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ShareLink getOrCreatePrimaryShareForAsset(String workspaceId, String taskId, String assetId, String actorUserId) {
        // #28: khoá theo taskId — 2 approve-send cùng lúc cho CÙNG task xếp hàng nối đuôi, khác task
        // thì không tranh nhau. Khoá xact-scoped, tự nhả khi transaction này commit/rollback.
        shareLinkRepository.acquireAdvisoryLock(LOCK_KEY_PREFIX + taskId);

        ShareLink share = shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(taskId, PRIMARY_SHARE_NAME)
                .orElseGet(() -> shareLinkRepository.save(ShareLink.builder()
                        .slug(UUID.randomUUID().toString())
                        .workspaceId(workspaceId)
                        .taskId(taskId)
                        .name(PRIMARY_SHARE_NAME)
                        .createdById(actorUserId)
                        .build()));

        // Idempotent qua UNIQUE(shareLinkId, assetId) đã có sẵn ở DB — không cần đọc trước.
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), share.getId(), assetId);

        return share;
    }
}
