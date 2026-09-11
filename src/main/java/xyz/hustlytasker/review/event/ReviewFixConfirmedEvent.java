package xyz.hustlytasker.review.event;

/**
 * F07 C3 (#41-42): resolve comment gốc còn mở + báo manager, cả hai best-effort — cùng lý do KHÔNG
 * durable như {@link TaskSentToClientEvent}.
 *
 * <p>RV Giai đoạn C (RV-5, 2026-09-10): mang {@code assetId} thay cho {@code versionId} — msg#41 đóng vòng feedback
 * của ASSET, tức trên mọi version, không chỉ head lúc bấm (editor thường up bản sửa rồi mới bấm "Đã sửa xong").
 */
public record ReviewFixConfirmedEvent(String workspaceId, String taskId, String assetId, String actorUserId) {
}
