package xyz.hustlytasker.review.service.impl;

import xyz.hustlytasker.review.service.TaskSyncService;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.request.SetAssetStatusRequest;
import xyz.hustlytasker.review.dto.response.AssetStatusResponse;
import xyz.hustlytasker.review.dto.response.StatusHistoryEntryResponse;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.service.ReviewAssetStatusService;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.review.util.ReviewActivityTypes;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * RV C3 + C7.
 *
 * <p><b>{@code ReviewAsset.statusId} không phải khoá ngoại</b> — nó chứa chuỗi status của Task (javadoc
 * {@code ReviewAsset}). Giá trị có hành vi duy nhất là {@code "Hoàn tất"}: điều kiện của confirm-complete, và bị F06
 * xoá khi có version mới. Endpoint này KHÔNG đụng Task.
 */
@Service
@RequiredArgsConstructor
public class ReviewAssetStatusServiceImpl implements ReviewAssetStatusService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    /**
     * Thứ tự khai báo của {@link TaskStatusCatalog}: 7 status lõi F04 rồi 6 status Review. Không mời chọn hai chính tả
     * di sản ({@code ASSIGNED_LEGACY}, {@code CANCELLED_LEGACY}) — không code path Java nào GHI chúng; PUT vẫn nhận vì
     * {@code isValidStatus} nhận.
     */
    static final List<String> STATUS_OPTIONS = List.of(
            TaskStatusCatalog.WAITING_FOR_ASSIGN,
            TaskStatusCatalog.ASSIGNED,
            TaskStatusCatalog.IN_PROGRESS,
            TaskStatusCatalog.REVISION,
            TaskStatusCatalog.OVERDUE,
            TaskStatusCatalog.COMPLETED,
            TaskStatusCatalog.CANCELLED,
            TaskStatusCatalog.REVIEW_A2,
            TaskStatusCatalog.REVIEW_A3,
            TaskStatusCatalog.REVIEW_A4,
            TaskStatusCatalog.REVIEW_A5,
            TaskStatusCatalog.REVIEW_A6,
            TaskStatusCatalog.REVIEW_A7
    );

    private final TaskSyncService taskSyncService;
    private final ReviewAssetRepository assetRepository;
    private final ReviewActivityRepository activityRepository;
    private final ReviewAccessGuard accessGuard;
    private final EntitlementsService entitlementsService;
    private final Clock clock;

    @Override
    public List<String> listStatusOptions() {
        return STATUS_OPTIONS;
    }

    @Override
    @Transactional
    public AssetStatusResponse setAssetStatus(String callerUserId, String assetId, SetAssetStatusRequest request) {
        String statusId = request.getStatusId();
        // Kiểm giá trị TRƯỚC khi tìm asset: câu trả lời không phụ thuộc asset nào nên không lộ gì.
        if (statusId != null && !TaskStatusCatalog.isValidStatus(statusId)) {
            throw new AppException(ErrorCode.REVIEW_ASSET_STATUS_INVALID);
        }

        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        accessGuard.requireVersionAccess(callerUserId, asset.getWorkspaceId());
        Workspace workspace = accessGuard.requireActiveWorkspace(asset.getWorkspaceId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        Integer expected = request.getExpectedRowVersion();
        if (expected != null && !expected.equals(asset.getRowVersion())) {
            throw new AppException(ErrorCode.REVIEW_ASSET_ROW_VERSION_MISMATCH);
        }
        if (Objects.equals(asset.getStatusId(), statusId)) {
            // Cùng bất biến của applyGuestDecisionStatus (F08): không đổi thì không bump rowVersion, không ghi activity.
            return AssetStatusResponse.fromEntity(asset);
        }

        String oldStatus = asset.getStatusId();
        int updated = expected != null
                ? assetRepository.casSetStatus(assetId, statusId, expected)
                : assetRepository.setStatus(assetId, statusId);
        if (updated == 0) {
            throw new AppException(ErrorCode.REVIEW_ASSET_ROW_VERSION_MISMATCH);
        }
        ReviewAsset after = assetRepository.findById(assetId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));

        // HashMap: fromStatus null là "chưa có status" — Map.of không nhận null.
        Map<String, Object> meta = new HashMap<>();
        meta.put("fromStatus", oldStatus);
        meta.put("toStatus", statusId);
        activityRepository.saveAndFlush(ReviewActivity.builder()
                .type(ReviewActivityTypes.ASSET_STATUS_CHANGED)
                .workspaceId(asset.getWorkspaceId())
                .taskId(asset.getTaskId())
                .assetId(assetId)
                .actorUserId(callerUserId)
                .meta(meta)
                .createdAt(LocalDateTime.now(clock))
                .build());

        AUDIT_LOG.info("event=REVIEW_ASSET_STATUS_SET userId={} workspaceId={} assetId={} from={} to={}",
                callerUserId, asset.getWorkspaceId(), assetId, oldStatus, statusId);

        // VX-E06: the last output approved can carry its parent to the client (workspace rule; off by default).
        if (TaskStatusCatalog.COMPLETED.equals(statusId)) {
            TaskSyncService.ParentAdvance advance = taskSyncService.advanceParentIfAllOutputsApproved(callerUserId, assetId);
            if (advance != TaskSyncService.ParentAdvance.NOT_APPLICABLE) {
                ReviewAsset now = assetRepository.findById(assetId).orElse(after);
                AssetStatusResponse response = AssetStatusResponse.fromEntity(now);
                response.setParentAdvance(advance.name());
                return response;
            }
        }
        return AssetStatusResponse.fromEntity(after);
    }

    @Override
    @Transactional(readOnly = true)
    public List<StatusHistoryEntryResponse> getStatusHistory(String callerUserId, String assetId) {
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        accessGuard.requireVersionAccess(callerUserId, asset.getWorkspaceId());

        return activityRepository.findByWorkspaceIdAndAssetIdAndTypeInOrderByCreatedAtAsc(
                        asset.getWorkspaceId(), assetId, ReviewActivityTypes.ASSET_STATUS_HISTORY_TYPES)
                .stream()
                .map(StatusHistoryEntryResponse::fromEntity)
                .toList();
    }
}
