package xyz.hustlytasker.review.service.impl;

import xyz.hustlytasker.review.service.TaskSyncService;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.request.SetAssetStatusRequest;
import xyz.hustlytasker.review.dto.response.AssetStatusResponse;
import xyz.hustlytasker.review.dto.response.StatusHistoryEntryResponse;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.GuestSessionRepository;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.ReviewAssetStatusService;
import xyz.hustlytasker.review.util.EditorFileScope;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.review.util.ReviewActivityTypes;
import xyz.hustlytasker.review.util.ReviewSendPolicy;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.service.TaskStatusHistoryService;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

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
    private final TaskRepository taskRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final ReviewSendPolicy reviewSendPolicy;
    private final ReviewAccessGuard accessGuard;
    private final EntitlementsService entitlementsService;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;
    // W7 (spec v2 §14 "trong trình phát"): the task's status-history rows of this cut, in the task endpoint's own shape.
    private final TaskStatusHistoryService taskStatusHistoryService;
    private final ReviewVersionRepository versionRepository;
    private final GuestSessionRepository guestSessionRepository;
    private final EditorFileScope editorFileScope;

    @Override
    public List<String> listStatusOptions() {
        return STATUS_OPTIONS;
    }

    /**
     * The decision commits on its own first; T1 runs after it, in its own transaction (W3-A, spec v2 principle 6 / R7):
     * the reviewer's approval must never be undone by the automation it sets off — before W3-A a T1 that lost its CAS
     * rolled the approval back with it (1128). Not {@code @Transactional} for that reason; the write is a
     * {@link TransactionTemplate}.
     */
    @Override
    public AssetStatusResponse setAssetStatus(String callerUserId, String assetId, SetAssetStatusRequest request) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        Decision decision = tx.execute(status -> decide(callerUserId, assetId, request));
        if (decision == null || !decision.approved()) {
            return decision == null ? null : decision.response();
        }
        // T1 (VX-E06, spec v2 §7.2): the last output approved can carry its parent to the client. Never throws.
        TaskSyncService.ParentAdvance advance = taskSyncService.advanceParentIfAllOutputsApproved(callerUserId, assetId);
        if (advance == TaskSyncService.ParentAdvance.NOT_APPLICABLE) {
            return decision.response();
        }
        // SENT reset the decisions for the client's round — answer with the asset as it is now.
        AssetStatusResponse response = assetRepository.findById(assetId)
                .map(AssetStatusResponse::fromEntity).orElse(decision.response());
        response.setParentAdvance(advance.name());
        return response;
    }

    /** The decision as written, and whether it was a fresh approval ("Hoàn tất") that T1 must look at. */
    private record Decision(AssetStatusResponse response, boolean approved) {
    }

    private Decision decide(String callerUserId, String assetId, SetAssetStatusRequest request) {
        String statusId = request.getStatusId();
        // Kiểm giá trị TRƯỚC khi tìm asset: câu trả lời không phụ thuộc asset nào nên không lộ gì.
        if (statusId != null && !TaskStatusCatalog.isValidStatus(statusId)) {
            throw new AppException(ErrorCode.REVIEW_ASSET_STATUS_INVALID);
        }

        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        accessGuard.requireAssetAccess(callerUserId, asset);
        Workspace workspace = accessGuard.requireActiveWorkspace(asset.getWorkspaceId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        Integer expected = request.getExpectedRowVersion();
        if (expected != null && !expected.equals(asset.getRowVersion())) {
            throw new AppException(ErrorCode.REVIEW_ASSET_ROW_VERSION_MISMATCH);
        }
        if (Objects.equals(asset.getStatusId(), statusId)) {
            // Cùng bất biến của applyGuestDecisionStatus (F08): không đổi thì không bump rowVersion, không ghi activity.
            return new Decision(AssetStatusResponse.fromEntity(asset), false);
        }
        if (TaskStatusCatalog.COMPLETED.equals(statusId) || TaskStatusCatalog.COMPLETED.equals(asset.getStatusId())) {
            requireNotSelfApproval(callerUserId, asset);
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

        return new Decision(AssetStatusResponse.fromEntity(after), TaskStatusCatalog.COMPLETED.equals(statusId));
    }

    /**
     * Spec v2 R5 / R6 (W3 fix): "Hoàn tất" on an output is the team's internal approval — what T1 and a whole-parent
     * Approve &amp; send read as "this output may go to the client unreviewed by the sender". The task's own editor marking
     * (or unmarking) their own output is not a review: refused unless the workspace lets them send to the client
     * themselves (Extended editor permissions, {@link ReviewSendPolicy}). Other statuses, and other members reviewing, are
     * unchanged — a reviewer who may not send still gets T1's NEEDS_SENDER (AC29).
     */
    private void requireNotSelfApproval(String callerUserId, ReviewAsset asset) {
        if (asset.getTaskId() == null) {
            return;
        }
        Task task = taskRepository.findByIdAndWorkspaceId(asset.getTaskId(), asset.getWorkspaceId()).orElse(null);
        if (task == null || !callerUserId.equals(task.getAssigneeId())) {
            return;
        }
        boolean admin = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, asset.getWorkspaceId())
                .map(m -> TaskAccessGuard.isAdmin(m.getRole())).orElse(false);
        if (!reviewSendPolicy.maySendToClient(callerUserId, admin, task)) {
            throw new AppException(ErrorCode.REVIEW_SELF_APPROVAL_NOT_ALLOWED);
        }
    }

    /**
     * The cut's activity and the task's §14 rows for this cut, merged oldest first (a row of each written in the same
     * moment keeps the task row first). Every line carries the v2 fields — see {@link StatusHistoryEntryResponse}.
     */
    @Override
    @Transactional(readOnly = true)
    public List<StatusHistoryEntryResponse> getStatusHistory(String callerUserId, String assetId) {
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        accessGuard.requireAssetAccess(callerUserId, asset);

        List<StatusHistoryEntryResponse> lines = new ArrayList<>();
        if (asset.getTaskId() != null) {
            // The task's own guard decides whether these rows are the caller's to read (empty when not, never a failure).
            taskStatusHistoryService.getStatusHistoryForAsset(callerUserId, asset.getTaskId(), assetId).stream()
                    .map(StatusHistoryEntryResponse::fromTaskStatus)
                    .forEach(lines::add);
        }

        List<ReviewActivity> activities = activityRepository.findByWorkspaceIdAndAssetIdAndTypeInOrderByCreatedAtAsc(
                asset.getWorkspaceId(), assetId, ReviewActivityTypes.ASSET_STATUS_HISTORY_TYPES);
        if (!activities.isEmpty()) {
            boolean admin = editorFileScope.isAdmin(callerUserId, asset.getWorkspaceId());
            Map<String, String> staffNames = taskStatusHistoryService.staffNames(activities.stream()
                    .map(ReviewActivity::getActorUserId).filter(Objects::nonNull).toList());
            Map<String, Integer> versionNumbers = versionNumbers(activities);
            // A client's email is for managers only, as on the task's history (§14 "tên + email").
            Map<String, String> guestEmails = admin ? guestEmails(activities) : Map.of();
            for (ReviewActivity activity : activities) {
                String name = activity.getActorUserId() != null
                        ? staffNames.get(activity.getActorUserId())
                        : activity.getGuestName();
                String email = activity.getActorUserId() == null && activity.getGuestSessionId() != null
                        ? guestEmails.get(activity.getGuestSessionId())
                        : null;
                lines.add(StatusHistoryEntryResponse.fromActivity(activity, name, email,
                        activity.getVersionId() == null ? null : versionNumbers.get(activity.getVersionId())));
            }
        }
        // Stable: equal moments keep the order they were added in (task rows first).
        lines.sort(Comparator.comparing(StatusHistoryEntryResponse::getCreatedAt,
                Comparator.nullsFirst(Comparator.naturalOrder())));
        return lines;
    }

    private Map<String, Integer> versionNumbers(List<ReviewActivity> activities) {
        List<String> ids = activities.stream().map(ReviewActivity::getVersionId).filter(Objects::nonNull).distinct().toList();
        return ids.isEmpty() ? Map.of()
                : versionRepository.findAllById(ids).stream()
                        .filter(v -> v.getVersionNumber() != null)
                        .collect(Collectors.toMap(ReviewVersion::getId, ReviewVersion::getVersionNumber, (a, b) -> a));
    }

    private Map<String, String> guestEmails(List<ReviewActivity> activities) {
        List<String> ids = activities.stream()
                .filter(a -> a.getActorUserId() == null)
                .map(ReviewActivity::getGuestSessionId).filter(Objects::nonNull).distinct().toList();
        return ids.isEmpty() ? Map.of()
                : guestSessionRepository.findAllById(ids).stream()
                        .filter(g -> g.getEmail() != null && !g.getEmail().isBlank())
                        .collect(Collectors.toMap(GuestSession::getId, GuestSession::getEmail, (a, b) -> a));
    }
}
