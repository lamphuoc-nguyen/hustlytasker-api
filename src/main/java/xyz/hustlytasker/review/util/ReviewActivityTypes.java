package xyz.hustlytasker.review.util;

import java.util.List;

/**
 * Tên loại {@code ReviewActivity}. Cột {@code type} là text tự do (không enum Postgres) nên các chuỗi này chỉ được
 * viết ở đây. Quy ước UPPER_SNAKE của Java — đúng nhãn của chính diagram F07
 * ({@code safeRecordActivity TASK_SENT_TO_CLIENT}).
 *
 * <p>RV (2026-09-10, chủ dự án chốt "Java hiện tại là chuẩn"): bỏ bản dotted theo hệ cũ của Giai đoạn C. Ba loại có từ
 * F07/F08 giữ nguyên giá trị như trước RV.
 */
public final class ReviewActivityTypes {

    private ReviewActivityTypes() {
    }

    /** F07 C2 msg#27. */
    public static final String TASK_SENT_TO_CLIENT = "TASK_SENT_TO_CLIENT";
    /** F08 C3 — khách quyết định trên {@code /r/}. */
    public static final String GUEST_DECISION_APPROVED = "GUEST_DECISION_APPROVED";
    public static final String GUEST_DECISION_CHANGES_REQUESTED = "GUEST_DECISION_CHANGES_REQUESTED";
    /** RV C3 — đổi {@code ReviewAsset.statusId}; meta {@code {fromStatus, toStatus}}. */
    public static final String ASSET_STATUS_CHANGED = "ASSET_STATUS_CHANGED";
    /** RV C2 — confirm-complete đưa task sang Hoàn tất từ một asset đã duyệt; meta {@code {fromStatus, toStatus}}. */
    public static final String TASK_COMPLETED_FROM_ASSET = "TASK_COMPLETED_FROM_ASSET";

    /**
     * RV C7 — các loại mà lịch sử trạng thái của asset đọc.
     *
     * <p>VX-R12: thêm {@link #TASK_SENT_TO_CLIENT}. Dòng đó vốn đã ghi kèm {@code assetId}, và nó là mốc mở đầu của
     * mọi quyết định phía khách — thiếu nó thì lịch sử hiện "khách đã duyệt" mà không nói bản cắt đã được gửi đi lúc nào.
     */
    public static final List<String> ASSET_STATUS_HISTORY_TYPES = List.of(
            TASK_SENT_TO_CLIENT,
            GUEST_DECISION_APPROVED,
            GUEST_DECISION_CHANGES_REQUESTED,
            ASSET_STATUS_CHANGED,
            TASK_COMPLETED_FROM_ASSET
    );
}
