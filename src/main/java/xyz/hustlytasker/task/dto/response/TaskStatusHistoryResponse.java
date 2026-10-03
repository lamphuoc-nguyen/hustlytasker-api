package xyz.hustlytasker.task.dto.response;

import xyz.hustlytasker.task.entity.TaskStatusHistory;

import java.time.LocalDateTime;

/**
 * Spec v2 §14 — one line of a task's status history, for staff (task detail, review player). Codes are machine values; the
 * page turns them into words ({@code switchCode} C1..T5 into the Media &amp; workflow labels).
 *
 * <p>{@code actorName}: the snapshot taken when the row was written (a client's self-declared name, the client of a portal
 * link), otherwise the staff member's current display name. {@code actorEmail} is only sent to the workspace's admins.
 */
public record TaskStatusHistoryResponse(
        String id,
        String taskId,
        String fromStatus,
        String toStatus,
        /** CHANGED or SKIPPED. */
        String outcome,
        /** Only on SKIPPED rows: TASK_CLOSED, NOT_A_VALID_PREDECESSOR, LOST_OPTIMISTIC_LOCK, VERSION_TRASHED, SWITCH_OFF... */
        String skipReason,
        /** VIDEO_READY, CLIENT_REQUEST_CHANGES, CLIENT_SILENCE, CRON_DEADLINE, MANUAL, DRAG, BULK, AI, PORTAL... */
        String trigger,
        /** C1..C3, T1..T5, ALWAYS_ON; null for a manual move. */
        String switchCode,
        /** USER, CLIENT, SYSTEM or AI. */
        String actorType,
        String actorUserId,
        String actorName,
        String actorEmail,
        String assetId,
        String versionId,
        Integer versionNumber,
        String reason,
        LocalDateTime createdAt
) {

    public static TaskStatusHistoryResponse of(TaskStatusHistory row, String actorName, String actorEmail) {
        return new TaskStatusHistoryResponse(
                row.getId(),
                row.getTaskId(),
                row.getFromStatus(),
                row.getToStatus(),
                name(row.getOutcome()),
                name(row.getSkipReason()),
                name(row.getTrigger()),
                name(row.getSwitchCode()),
                name(row.getActorType()),
                row.getChangedByUserId(),
                actorName,
                actorEmail,
                row.getAssetId(),
                row.getVersionId(),
                row.getVersionNumber(),
                row.getReason(),
                row.getCreatedAt());
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }
}
