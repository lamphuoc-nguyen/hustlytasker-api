package xyz.hustlytasker.review.event;

/**
 * F07 C2 (#27-32): "flip A5 đã commit, phần còn lại (activity log, ShareLink, notify khách) là
 * bridge best-effort" — xem javadoc {@code TaskSyncServiceImpl.onTaskSentToClient}.
 *
 * <p>KHÔNG durable (khác {@link ReviewUploadCompletedEvent}): xử lý bằng
 * {@code @TransactionalEventListener(AFTER_COMMIT)} thường, không phải
 * {@code @ApplicationModuleListener}. Lý do: mọi việc trong bridge này là best-effort theo đúng #32
 * ("không 500, flip A5 đã commit") — một sự kiện DURABLE sẽ RETRY VĨNH VIỄN qua mỗi lần app khởi
 * động lại nếu bridge cứ lỗi hoài (vd bug thật trong code), khác hẳn ý định "log rồi bỏ qua" của
 * diagram. Cùng lựa chọn với {@code TaskAdminNotificationEvent} (F05), không phải với dispatch-to-Mux
 * (F06) — đó là việc BẮT BUỘC phải thành công cuối cùng, việc này thì không.
 */
public record TaskSentToClientEvent(String workspaceId, String taskId, String assetId, String actorUserId) {
}
