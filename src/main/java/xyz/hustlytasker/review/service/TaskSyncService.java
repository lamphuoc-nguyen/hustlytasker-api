package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.response.TaskStatusFlipResponse;

/**
 * F07 C2/C3 — "TaskSyncService" (TS) của sequence diagram: duyệt-gửi-khách + editor xác nhận đã sửa.
 * F08 C6/C7 thêm hai method của phía KHÁCH vào chính interface này (thay vì dựng một service song
 * song) — checklist F08 §5 chốt đúng vậy: đây vẫn là một cánh cửa ghi duy nhất từ module
 * {@code review} sang module {@code task}, F08 không mở thêm cửa mới.
 */
public interface TaskSyncService {

    /** C2, sequence #14-33. */
    TaskStatusFlipResponse approveAndSendToClient(String callerUserId, String assetId);

    /** C3, sequence #34-43. */
    TaskStatusFlipResponse confirmFixDone(String callerUserId, String assetId);

    /**
     * RV C1 — state F07 "F8 markFeedbackDone (admin chốt phiên feedback)" + "F8 mở vòng feedback mới (multi-round)":
     * A2 hoặc A4 → A3. Admin-only.
     */
    TaskStatusFlipResponse markFeedbackDone(String callerUserId, String assetId);

    /**
     * RV C2 — state F07 "confirmTaskHoanTat (asset ở status Hoàn tất, banner FR-D02)": A2/A5 → Hoàn tất
     * ({@code Q-RV-9} theo diagram). Task đã Hoàn tất ⇒ no-op, không gửi thư lần hai.
     */
    TaskStatusFlipResponse confirmTaskComplete(String callerUserId, String taskId);

    /**
     * F08 C6 (msg#50-51) — khách bấm "Request changes" trên bản HEAD.
     *
     * <p><b>KHÔNG ném exception, KHÔNG trả lỗi.</b> Trả {@code true} nếu có thay đổi thật, {@code false}
     * nếu không có gì để làm (task đã kết thúc vòng đời, đã lưu trữ, đang ở trạng thái không phải của
     * khách, hoặc thua CAS). Lý do: quyết định của khách ĐÃ được ghi vào {@code ReviewVersion} trước
     * khi tới đây và khách đã đáng được 200 (msg#59) — làm hỏng request của khách vì Task không đồng
     * bộ được là đổi một lỗi nhìn thấy được lấy một lỗi không sửa được. Cái thua ở đây do listener
     * backup của C10 nhặt lại (A14).
     *
     * @return có thay đổi Task hay không — {@code false} cũng là câu trả lời hợp lệ và listener backup
     *         dựa vào tính idempotent đó.
     */
    boolean syncTaskOnGuestChangesRequested(String taskId, String guestSessionId);

    /**
     * F08 C7 (msg#54) — khách bấm "Approve" trên bản HEAD: chỉ đóng dấu {@code clientReview=APPROVED},
     * KHÔNG đụng {@code Task.status}.
     *
     * <p>Sequence chỉ ghi {@code task.updateMany clientReview=APPROVED} cho nhánh này; không có
     * {@code delegateFlip} nào như nhánh request_changes có ở msg#51, và cả hai state diagram đều
     * không vẽ cạnh nào từ khách-duyệt sang {@code Hoàn tất}. "Hoàn tất" là quyết định của người quản
     * lý, không phải hệ quả tự động của một cú bấm từ khách — đừng thêm.
     *
     * <p>Cùng hợp đồng không-ném-lỗi như {@link #syncTaskOnGuestChangesRequested}.
     */
    boolean settleTaskOnGuestApproved(String taskId, String guestSessionId);

    // ================================================================================ RV Giai đoạn B

    /** Kết quả một cú lật do sự kiện: {@code applied=false} là câu trả lời hợp lệ, không phải lỗi. */
    record EventFlip(boolean applied, String fromStatus, String toStatus) {
    }

    /**
     * RV-1 — cạnh "F7 Mux READY" của state diagram F07 + note READY của F16: một version VIDEO vừa READY
     * ⇒ {@link #revokeClientExposureOnNewVersion} → {@link #syncTaskFromReviewEvent} sang A2 → báo manager
     * nếu một trong hai bước đổi dữ liệu. Gọi từ listener bền, sau khi READY đã commit.
     */
    void syncTaskOnVersionReady(String workspaceId, String assetId, String versionId, String uploaderId);

    /**
     * Lật task sang {@code targetStatus} vì một SỰ KIỆN (không có người bấm): bỏ qua task terminal/lưu trữ,
     * đã ở đích thì no-op, chặn bằng {@code TaskStatusCatalog.REVIEW_EVENT_PREDECESSORS}. Không ném.
     */
    EventFlip syncTaskFromReviewEvent(String taskId, String workspaceId, String targetStatus);

    /**
     * Head mới trong khi khách đang cầm link sống ({@code clientReview ∈ {AWAITING, CHANGES}}): thu hồi mọi
     * link còn sống chứa asset, xoá {@code clientReview}, kéo task A5/A6/A7 về A2.
     *
     * @return status trước khi bị kéo về A2, hoặc {@code null} nếu không kéo
     */
    String revokeClientExposureOnNewVersion(String taskId, String assetId, String workspaceId);
}
