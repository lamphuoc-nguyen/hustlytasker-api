package xyz.hustlytasker.portal.service;

/**
 * F09 Giai đoạn C, cụm 2/3 (msg#14-33) — khách duyệt hoặc yêu cầu chỉnh sửa một deliverable qua token.
 *
 * <p><b>Bốn bất biến áp cho cả hai method:</b>
 * <ol>
 *   <li>{@code scope.canApprove() == false} đóng CẢ HAI cụm — đúng một chỗ kiểm, không lặp lại ở
 *       controller.</li>
 *   <li>Task ngoài phạm vi ném {@link xyz.hustlytasker.common.exception.ErrorCode#PORTAL_LINK_UNAVAILABLE},
 *       giống hệt token hỏng — msg#18 gộp hai lý do làm một câu.</li>
 *   <li>Approve: guard "đã quyết định" (msg#19-style) chạy TRƯỚC guard "đúng pha" (msg#20-style) — §0.2(2) của
 *       checklist, thứ tự là hợp đồng. Request changes (spec v2 §9.3): nhận trên mọi task đã đưa tới tay khách
 *       ({@code PortalDerive.wasSentToClient}), kể cả Hoàn tất (chỉ lưu ghi chú, R1/AC17).</li>
 *   <li>Ghi là một CAS nguyên tử theo {@code version} — 0 dòng nghĩa là ai đó vừa đổi dưới chân
 *       ({@link xyz.hustlytasker.common.exception.ErrorCode#TASK_VERSION_CONFLICT}), không phải lỗi của
 *       khách.</li>
 * </ol>
 *
 * <p><b>Spec v2 V8/§16:</b> không quyết định nào của khách đưa task tới Hoàn tất — duyệt chỉ ghi nhận, Hoàn tất (chốt lương)
 * là việc của admin.
 */
public interface ClientDecisionService {

    /** msg#14-25. */
    void approveDeliverable(ShareLinkScope scope, String taskId);

    /** msg#26-33. {@code rawFeedback} được {@code sanitizeClientText} TRƯỚC khi kiểm rỗng (msg#28-29). */
    void requestChanges(ShareLinkScope scope, String taskId, String rawFeedback);
}
