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
     * F08 C6 (msg#50-51) / spec v2 V5 (§9.3) — khách bấm "Request changes" trên bản HEAD: A5 → A6 (C2), trạng thái mở
     * khác → Revision (AC12), A6/A7 đứng yên (AC11), task đã đóng không đổi (R1, AC17), C2 tắt chỉ ghi dấu
     * {@code clientReview}. Hạn chót luôn giữ (R3'). Mọi nhánh ghi một dòng lịch sử mang danh tính khách (§14).
     *
     * <p><b>KHÔNG ném exception, KHÔNG trả lỗi.</b> Trả {@code true} nếu có thay đổi thật, {@code false}
     * nếu không có gì để làm (task đã kết thúc vòng đời, đã lưu trữ, đang ở trạng thái không lật, hoặc thua CAS). Lý
     * do: quyết định của khách ĐÃ được ghi vào {@code ReviewVersion} trước khi tới đây và khách đã đáng được 200 (msg#59)
     * — làm hỏng request của khách vì Task không đồng bộ được là đổi một lỗi nhìn thấy được lấy một lỗi không sửa được.
     * Cái thua ở đây do listener backup của C10 nhặt lại (A14).
     *
     * @param assetId   the cut the client decided on — §14 "Video, bản liên quan" on the history row (null if unknown)
     * @param versionId the version they decided on (the head at the time); its number is looked up for the row
     * @param eventKey  the decision's identity (R8) — the backup listener replays with the same key, so a skip row is
     *                  written once; null = no de-duplication
     * @return có thay đổi Task hay không — {@code false} cũng là câu trả lời hợp lệ và listener backup
     *         dựa vào tính idempotent đó.
     */
    boolean syncTaskOnGuestChangesRequested(String taskId, String guestSessionId, String assetId, String versionId,
                                            String eventKey);

    /**
     * F08 C7 (msg#54) / spec v2 V8 (§9.5) — khách bấm "Approve" trên bản HEAD: chỉ đóng dấu {@code clientReview=APPROVED}
     * (kể cả khi task chưa từng qua "gửi khách"), KHÔNG đụng {@code Task.status}.
     *
     * <p>"Hoàn tất" là chốt lương editor, quyết định của admin (V9, §16) — không phải hệ quả tự động của một cú bấm từ
     * khách. Đừng thêm.
     *
     * <p>Cùng hợp đồng không-ném-lỗi như {@link #syncTaskOnGuestChangesRequested}.
     *
     * <p>Spec v2 §14 (W1-A 2e): the approval is on the task's history like the portal's — one SKIPPED row (the task stays
     * where it is), trigger {@code CLIENT_APPROVE}, the client by the name and email they typed, the cut and version,
     * keyed by {@code eventKey} so the backup listener's replay adds nothing.
     */
    boolean settleTaskOnGuestApproved(String taskId, String guestSessionId, String assetId, String versionId,
                                      String eventKey);

    // ================================================================================ Spec v2 §9.1 — a cut is ready

    /**
     * A version (video, image or PDF) became the asset's head: READY (Mux webhook or janitor), an image's complete, a
     * restore or a stack. Gọi từ listener bền, sau khi READY đã commit. Spec v2 §9.1, replacing VX-E08's "no automatic
     * move" (decision 2026-10-03):
     * <ol>
     *   <li>V7, always on: the client loses a link that would now show this unapproved cut; a task in the client group
     *       goes back to A2 (A6 → A7 instead when T3 may act for the uploader). Managers are told, always.</li>
     *   <li>C1: Đang thực hiện / Revision / A4 / A5 → A2 (V1); Nhận task → Quá hạn (E1); Quá hạn stays (E1b) —
     *       managers told; A3/A6 wait for "Confirm fix done" or T3; closed tasks never move (R1).</li>
     * </ol>
     * Never throws for a rule that does not apply; each change and each skip is one history row (§14). A replay of the
     * same READY changes and announces nothing (R8, AC2).
     */
    void syncTaskOnVersionReady(String workspaceId, String assetId, String versionId, String uploaderId);

    /**
     * {@link #syncTaskOnVersionReady(String, String, String, String)} as the READY listener calls it.
     *
     * @param newCut              true when the cut finished processing (the uploader's submission); false when an admin's
     *                            restore or stack moved the head — then only V7 runs, the C1/T3 part is recorded as a skip
     *                            (§9.2 ties E1 to the editor's own submission)
     * @param linksRevokedEarlier links V7 already revoked in the transaction that moved the head (ClientLinkRevoker)
     */
    void syncTaskOnVersionReady(String workspaceId, String assetId, String versionId, String uploaderId, boolean newCut,
                                int linksRevokedEarlier);

    /**
     * §9.1 step 3 / AC18 — the version (or its asset) was binned while it processed and has now become READY: only its
     * technical metadata was stored. Nothing happens to the task, nobody is told, no link is revoked; this writes the
     * one history row that says why (skip reason VERSION_TRASHED). Joins the caller's (READY) transaction, never throws.
     */
    void recordReadyOnTrashedVersion(String workspaceId, String assetId, String versionId, String uploaderId);

    /** VX-E06 — what happened to a parent deliverable after one of its outputs was approved. */
    enum ParentAdvance {
        /** The rule is off, the task isn't a parent, or it isn't at a stage that can go to the client. */
        NOT_APPLICABLE,
        /** Some output still has no approval. */
        OUTPUTS_PENDING,
        /** Every output is approved, but the person who approved the last one may not send to the client. */
        NEEDS_SENDER,
        /** Sent to the client: task at A5, every output on the task's client link, output decisions cleared for the client round. */
        SENT
    }

    /**
     * VX-E06 "advance parent after all outputs approved" — called in the same transaction right after an output's
     * decision was set to approved. Required outputs = every live output of the task. Never throws for a rule that
     * doesn't apply: the output's own decision stands either way.
     */
    ParentAdvance advanceParentIfAllOutputsApproved(String callerUserId, String assetId);

    /**
     * VX-E06 "reopen after client feedback" — the scheduler found a task at A5 whose client commented and then went
     * quiet: A5 -> A6 with {@code clientReview=CHANGES}, as if they had pressed request-changes. False when the task has
     * moved on meanwhile (nothing to do).
     */
    boolean reopenAfterClientFeedback(String taskId, String workspaceId);
}
