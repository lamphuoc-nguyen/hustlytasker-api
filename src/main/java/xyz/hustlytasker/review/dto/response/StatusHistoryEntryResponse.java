package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.task.dto.response.TaskStatusHistoryResponse;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * RV C7 + spec v2 §14 (W7) — one line of a cut's history in the review player, oldest first. Two kinds of line:
 * <ul>
 *   <li>{@code type = TASK_STATUS}: a row of the TASK's status history for this cut (or task-level, tied to no cut) —
 *       every v2 field exactly as {@code GET /tasks/{id}/status-history} returns it ({@link TaskStatusHistoryResponse},
 *       the same mapper): from → to, {@code outcome} CHANGED / SKIPPED, {@code skipReason}, {@code trigger},
 *       {@code switchCode}, the actor, the cut and version, {@code reason}.</li>
 *   <li>any other {@code type}: the cut's own activity ({@code ReviewActivity} — sent to the client, the client's
 *       decisions, the cut's status, completion). Same v2 actor and version fields (who, which version); the automation
 *       fields ({@code outcome}, {@code skipReason}, {@code trigger}, {@code switchCode}, {@code reason}) stay null — an
 *       activity line records what happened to the cut, not a task status move. {@code fromStatus}/{@code toStatus} are
 *       the cut's status ({@code meta}) when the activity has one.</li>
 * </ul>
 * {@code actorEmail} (a client's) is only sent to the workspace's admins. Legacy fields ({@code actorUserId},
 * {@code guestName}, {@code meta}) are kept for older readers.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class StatusHistoryEntryResponse {

    /** {@link #type} of a task status-history row (§14). */
    public static final String TASK_STATUS = "TASK_STATUS";

    private String id;
    private String type;
    private String taskId;
    private String assetId;
    private String versionId;
    private Integer versionNumber;
    private String fromStatus;
    private String toStatus;
    /** CHANGED or SKIPPED on a {@link #TASK_STATUS} line; null on an activity line. */
    private String outcome;
    private String skipReason;
    private String trigger;
    private String switchCode;
    /** USER, CLIENT, SYSTEM or AI. */
    private String actorType;
    private String actorUserId;
    private String actorName;
    private String actorEmail;
    private String reason;
    /** The client's name on a client line (legacy; {@link #actorName} carries it too). */
    private String guestName;
    private Object meta;
    private LocalDateTime createdAt;

    /** A task status-history row, every field as the task endpoint maps it. */
    public static StatusHistoryEntryResponse fromTaskStatus(TaskStatusHistoryResponse row) {
        return StatusHistoryEntryResponse.builder()
                .id(row.id())
                .type(TASK_STATUS)
                .taskId(row.taskId())
                .assetId(row.assetId())
                .versionId(row.versionId())
                .versionNumber(row.versionNumber())
                .fromStatus(row.fromStatus())
                .toStatus(row.toStatus())
                .outcome(row.outcome())
                .skipReason(row.skipReason())
                .trigger(row.trigger())
                .switchCode(row.switchCode())
                .actorType(row.actorType())
                .actorUserId(row.actorUserId())
                .actorName(row.actorName())
                .actorEmail(row.actorEmail())
                .reason(row.reason())
                .guestName("CLIENT".equals(row.actorType()) ? row.actorName() : null)
                .createdAt(row.createdAt())
                .build();
    }

    /**
     * One activity of the cut. {@code actorName}: the client's own name, else the staff member's display name (null for
     * a deleted account or the system); {@code actorEmail}: the client's, already left out for a non-admin caller.
     */
    public static StatusHistoryEntryResponse fromActivity(ReviewActivity activity, String actorName, String actorEmail,
                                                          Integer versionNumber) {
        String actorType = activity.getActorUserId() != null ? "USER"
                : activity.getGuestSessionId() != null || activity.getGuestName() != null ? "CLIENT"
                : "SYSTEM";
        return StatusHistoryEntryResponse.builder()
                .id(activity.getId())
                .type(activity.getType())
                .taskId(activity.getTaskId())
                .assetId(activity.getAssetId())
                .versionId(activity.getVersionId())
                .versionNumber(versionNumber)
                .fromStatus(metaString(activity.getMeta(), "fromStatus"))
                .toStatus(metaString(activity.getMeta(), "toStatus"))
                .actorType(actorType)
                .actorUserId(activity.getActorUserId())
                .actorName(actorName)
                .actorEmail(actorEmail)
                .guestName(activity.getGuestName())
                .meta(activity.getMeta())
                .createdAt(activity.getCreatedAt())
                .build();
    }

    private static String metaString(Object meta, String key) {
        if (meta instanceof Map<?, ?> map && map.get(key) instanceof String value) {
            return value;
        }
        return null;
    }
}
