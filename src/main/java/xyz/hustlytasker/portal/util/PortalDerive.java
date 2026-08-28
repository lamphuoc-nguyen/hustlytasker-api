package xyz.hustlytasker.portal.util;

import xyz.hustlytasker.task.util.TaskStatusCatalog;

/**
 * F09 · {@code portal-derive.ts} — dịch trạng thái NỘI BỘ của một Task sang thứ khách hàng được phép thấy.
 *
 * <p><b>A10: {@link #isClientFacingPhase} uỷ quyền cho {@link TaskStatusCatalog#CLIENT_FACING}, và cố ý
 * KHÔNG port đoạn prose của diagram.</b> Ghi chú trên state diagram mô tả cổng là
 * {@code clientReview != null || status chứa chữ "khách"} — đọc nguyên văn thì nó nhận cả
 * {@code REVIEW_A6}/{@code REVIEW_A7}. Không port vì hai lý do độc lập:
 *
 * <ol>
 *   <li><b>State diagram tự bác nó:</b> hai cạnh duy nhất do khách kéo đi đều xuất phát từ {@code A5}
 *       ({@code A5 → Approved}, {@code A5 → Changes}). Không có cạnh nào rời {@code A6}/{@code A7}.</li>
 *   <li><b>Vế đầu của cổng legacy là một lỗ thật trong bản port này.</b> F07 GHI
 *       {@code clientReview = "AWAITING"} xuống DB ({@code TaskSyncServiceImpl:174}) — trái với ghi chú
 *       của diagram vốn bảo giá trị đó chỉ tồn tại trong bộ nhớ. Hệ quả: sau khi khách yêu cầu sửa,
 *       {@code clientReview = "CHANGES"} (khác null) trong lúc task nằm ở {@code Revision}, nên
 *       {@code clientReview != null} là TRUE và cổng legacy sẽ MỞ — khách duyệt được đúng thứ editor
 *       đang sửa dở. {@code CLIENT_FACING} đóng lỗ đó vì {@code Revision} không nằm trong tập.</li>
 * </ol>
 *
 * <p>Port nguyên văn prose ở đây không chỉ "rộng hơn" — nó mang vào một defect. Đừng "sửa lại cho khớp
 * diagram".
 *
 * <p><b>Cố ý KHÔNG có {@code clientLabelOf}.</b> Class diagram có method đó, nhưng nó sinh ra CHUỖI CHỮ
 * khách hàng đọc, mà bản port này không có nguồn nào cho các chuỗi legacy đó. Bịa nhãn mới là đổi thứ
 * người dùng nhìn thấy — đúng thứ §1.1 cấm. API trả về mã ổn định ({@link PortalTaskStatus}); phần chữ
 * thuộc về frontend, nơi chuỗi legacy đang nằm.
 */
public final class PortalDerive {

    /** Giá trị {@code Task.clientReview} do F08/F09 ghi. Cột là text tự do, không có enum ở DB. */
    public static final String CLIENT_REVIEW_APPROVED = "APPROVED";
    public static final String CLIENT_REVIEW_CHANGES = "CHANGES";

    private PortalDerive() {
    }

    /**
     * A10 — task có đang ở pha mà khách được phép bấm Approve / Request changes không.
     * Uỷ quyền trọn vẹn cho {@code TaskStatusCatalog}: một luật, một định nghĩa, dùng chung với guard của
     * F07. Xem javadoc class về việc vì sao không dùng công thức của diagram.
     */
    public static boolean isClientFacingPhase(String status) {
        return status != null && TaskStatusCatalog.CLIENT_FACING.contains(status);
    }

    /**
     * msg#11 {@code clientStatus derive} — trạng thái mà portal hiển thị.
     *
     * <p>Thứ tự các nhánh khớp CHÍNH XÁC thứ tự guard của cụm 2 (msg#18→#20), để thứ portal hiện ra không
     * bao giờ mâu thuẫn với thứ endpoint chấp nhận:
     * <ul>
     *   <li>{@code isArchived} ⇒ {@link PortalTaskStatus#CLOSED} — state diagram: "Đã hủy — isArchived
     *       true, clientStatus Closed".</li>
     *   <li>{@code clientReview = CHANGES} ⇒ {@link PortalTaskStatus#CHANGES_REQUESTED}.</li>
     *   <li>{@code status = Hoàn tất} <b>hoặc</b> {@code clientReview = APPROVED} ⇒
     *       {@link PortalTaskStatus#APPROVED}. Vế "hoặc" là nguyên văn điều kiện msg#19
     *       ({@code [đã Hoàn tất / clientReview APPROVED]}) — một task đã Hoàn tất được coi là đã duyệt
     *       kể cả khi chưa ai đóng dấu {@code clientReview}, nếu không portal sẽ mời khách duyệt một thứ
     *       mà endpoint chắc chắn từ chối.</li>
     *   <li>{@link #isClientFacingPhase} ⇒ {@link PortalTaskStatus#AWAITING_REVIEW} — đây là chỗ
     *       "AWAITING" được sinh ra, và nó là giá trị SUY RA chứ không phải giá trị đọc từ cột.</li>
     *   <li>còn lại ⇒ {@link PortalTaskStatus#IN_PROGRESS}, gộp mọi pha nội bộ làm một. Khách không cần
     *       và không được biết task đang ở A2 hay A3 — đó là từ vựng nội bộ.</li>
     * </ul>
     */
    public static PortalTaskStatus deriveClientStatus(String status, String clientReview, boolean archived) {
        if (archived) {
            return PortalTaskStatus.CLOSED;
        }
        if (CLIENT_REVIEW_CHANGES.equals(clientReview)) {
            return PortalTaskStatus.CHANGES_REQUESTED;
        }
        if (TaskStatusCatalog.COMPLETED.equals(status) || CLIENT_REVIEW_APPROVED.equals(clientReview)) {
            return PortalTaskStatus.APPROVED;
        }
        if (isClientFacingPhase(status)) {
            return PortalTaskStatus.AWAITING_REVIEW;
        }
        return PortalTaskStatus.IN_PROGRESS;
    }

    /** {@code deriveNeedsYou} — có đang chờ khách bấm gì không. Chỉ đúng một trạng thái thoả. */
    public static boolean needsClientAction(String status, String clientReview, boolean archived) {
        return deriveClientStatus(status, clientReview, archived) == PortalTaskStatus.AWAITING_REVIEW;
    }

    /**
     * State diagram: task đã huỷ chỉ hiện "tombstone" nếu khách ĐÃ từng hành động
     * ({@code clientReview} là {@code APPROVED} hoặc {@code CHANGES}). Huỷ trước khi khách kịp làm gì thì
     * biến mất khỏi portal hoàn toàn — nhãn nằm trên đúng cạnh {@code Cancelled → end}.
     */
    public static boolean isVisibleToClient(String clientReview, boolean archived) {
        if (!archived) {
            return true;
        }
        return CLIENT_REVIEW_APPROVED.equals(clientReview) || CLIENT_REVIEW_CHANGES.equals(clientReview);
    }
}
