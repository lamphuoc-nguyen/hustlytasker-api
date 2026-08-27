package xyz.hustlytasker.review.event;

/**
 * F07 C3 (#41-42): resolve comment gốc còn mở + báo manager, cả hai best-effort — cùng lý do KHÔNG
 * durable như {@link TaskSentToClientEvent}.
 *
 * <p>{@code versionId} là {@code ReviewAsset.currentVersionId} tại thời điểm confirm-fix — có thể
 * null nếu asset chưa từng có version nào (không nên xảy ra ở trạng thái A3/A6, nhưng listener vẫn
 * phải chịu được null thay vì NPE).
 */
public record ReviewFixConfirmedEvent(String workspaceId, String taskId, String versionId, String actorUserId) {
}
