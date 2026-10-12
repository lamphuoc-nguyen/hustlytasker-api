package xyz.hustlytasker.review.event;

/**
 * RV Giai đoạn B ({@code RV-1}) — một version vừa sang {@code READY} và cả nó lẫn asset của nó còn sống: VIDEO qua Mux
 * (webhook hoặc đối chiếu janitor), ẢNH ngay lúc {@code complete} (RV H2, {@code Q-RV-20}).
 *
 * <p><b>DURABLE</b> ({@code @ApplicationModuleListener} + bảng {@code event_publication} của V6), khác
 * {@code TaskSentToClientEvent}. Lý do: phần đồng bộ Task là thứ luồng review KHÔNG chạy được nếu thiếu —
 * approve-send đòi A2/A4/A7, và chỉ cạnh này đưa task tới A2 mà không cần ai đổi status tay. Chạy ở một
 * transaction RIÊNG sau khi READY commit: lỗi phía Task không bao giờ được làm version mất READY (hệ cũ
 * {@code inngest.ts}, bình luận "Best-effort: the version is already READY").
 *
 * <p><b>Ảnh cũng phát ({@code Q-RV-20}, chủ dự án chốt 2026-09-11 — bỏ D-RV-4).</b> Hệ cũ không đồng bộ Task ở đường ảnh
 * nên link khách cũ vẫn sống và khách thấy ngay bản chưa ai duyệt. Java đi đúng luồng video: thu hồi link, task về A2
 * để nội bộ duyệt, {@code approve-send} tạo link mới — khách chỉ thấy bản đã qua duyệt và duyệt/góp ý luôn gắn đúng
 * version đã gửi.
 *
 * <p>{@code taskId} cố ý KHÔNG mang theo: listener đọc lại asset lúc chạy, nên asset bị gỡ khỏi task hoặc
 * vào thùng rác trong khoảng giữa sẽ được thấy.
 *
 * <p><b>Spec v2 (W1 fix), two fields at the end</b> — an event written before them deserializes with nulls, read as
 * "a cut became ready, nothing revoked yet" (the pre-fix behaviour):
 * <ul>
 *   <li>{@code cause}: only a cut that finished processing is the editor's submission (§9.1, §9.2 — V1, E1, E1b, T3). A
 *       head moved by an admin's restore or stack runs V7 only.</li>
 *   <li>{@code linksRevoked}: V7's revoke already ran in the transaction that moved the head ({@code ClientLinkRevoker});
 *       the listener needs the count for the managers' notice and for "was there a live link" (§9.1 step 4).</li>
 * </ul>
 */
public record ReviewVersionReadyEvent(
        String workspaceId,
        String assetId,
        String versionId,
        String uploaderId,
        Cause cause,
        Integer linksRevoked
) {

    /** What moved the head. */
    public enum Cause {
        /** The cut finished processing (Mux READY, an image or PDF completing) — the uploader's submission. */
        PIPELINE_READY,
        /** An admin restored the cut (or its asset) from the trash. */
        HEAD_RESTORED,
        /** An admin stacked another asset's versions onto this one. */
        STACKED,
        /**
         * W3 fix (R5): an admin binned or split off the head while the task was with the client — an older cut is the
         * head now, maybe one never sent. V7 only, like a restore.
         */
        HEAD_REVERTED
    }

    /** Null (an event from before the field) is a processed cut, as every event then was. */
    public boolean newCut() {
        return cause == null || cause == Cause.PIPELINE_READY;
    }

    public int linksRevokedOrZero() {
        return linksRevoked == null ? 0 : linksRevoked;
    }
}
