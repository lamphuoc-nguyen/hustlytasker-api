package xyz.hustlytasker.review.event;

/**
 * F07 C3 (#41-42): resolve comment gốc còn mở + báo manager, cả hai best-effort — cùng lý do KHÔNG
 * durable như {@link TaskSentToClientEvent}.
 *
 * <p>RV Giai đoạn C (RV-5, 2026-09-10): mang {@code assetId} thay cho {@code versionId} — msg#41 đóng vòng feedback
 * của ASSET, tức trên mọi version, không chỉ head lúc bấm (editor thường up bản sửa rồi mới bấm "Đã sửa xong").
 *
 * <p>Spec v2 (2026-10-03): {@code notifyManagers = false} when the managers already get one notice for the same event
 * — a revised cut that arrived while the client held the link (V7 + T3, A6 → A7): the revoke notice says it all, and §11
 * allows one notice per person per event.
 *
 * <p>W5-A (2026-10-04), three fields at the end — an event stored before them reads nulls (an internal round confirmed by
 * hand, as before): {@code fromStatus}/{@code toStatus} say which round (A3 → A4 internal, 11-5; A6 → A7 the client's,
 * 11-10) so the managers' notice can say so; {@code autoVersionNumber} is set when T3 did it, naming the cut.
 */
public record ReviewFixConfirmedEvent(String workspaceId, String taskId, String assetId, String actorUserId,
                                      boolean notifyManagers, String fromStatus, String toStatus,
                                      Integer autoVersionNumber, boolean auto) {

    /** "Confirm fix done" pressed, or T3 doing it on its own: the managers are told. */
    public ReviewFixConfirmedEvent(String workspaceId, String taskId, String assetId, String actorUserId) {
        this(workspaceId, taskId, assetId, actorUserId, true, null, null, null, false);
    }

    public ReviewFixConfirmedEvent(String workspaceId, String taskId, String assetId, String actorUserId,
                                   boolean notifyManagers) {
        this(workspaceId, taskId, assetId, actorUserId, notifyManagers, null, null, null, false);
    }
}
