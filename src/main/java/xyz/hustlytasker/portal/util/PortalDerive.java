package xyz.hustlytasker.portal.util;

import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.util.Set;

/**
 * F09 · {@code portal-derive.ts} — dịch trạng thái NỘI BỘ của một Task sang thứ khách hàng được phép thấy.
 *
 * <p><b>Spec v2 (W1-B): tập quyết định là của RIÊNG portal ({@link #DECISION_STATUSES}, {@link #CLIENT_ROUND_STATUSES}),
 * không còn uỷ quyền cho {@link TaskStatusCatalog#CLIENT_FACING}.</b> CLIENT_FACING nói "status nào chỉ admin được đặt" (R6) —
 * nó sẽ lớn lên (A6/A7 thuộc nhóm Khách duyệt), và nếu cổng quyết định của khách vẫn dựa vào nó thì mỗi lần nới luật quyền của
 * nhân viên là một lần nới thứ khách được bấm. Hai câu hỏi khác nhau, hai tập khác nhau.
 *
 * <p><b>A10: cổng cố ý KHÔNG port đoạn prose của diagram.</b> Ghi chú trên state diagram mô tả cổng là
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
 * diagram". (Lỗ đó là lỗ của DUYỆT: Approve vẫn chỉ ở A5. Yêu cầu sửa thì spec v2 §9.3 cố ý nhận rộng hơn —
 * {@link #wasSentToClient} — vì nó không bao giờ chốt gì: ở ngoài A5 nó chỉ lưu ghi chú, hoặc mở lại task để sửa.)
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

    /**
     * §12 — status DUY NHẤT mà portal mời khách quyết định ("Ready for your review", nút Approve + Request changes): A5.
     * Viết tay ở đây chứ không suy từ tập nào của catalog — xem javadoc lớp.
     */
    public static final Set<String> DECISION_STATUSES = Set.of(TaskStatusCatalog.REVIEW_A5);

    /**
     * §9.3 "task ở nhóm Khách duyệt" — các status mà task đang nằm trong tay khách (A5/A6/A7). Một yêu cầu sửa ở đây luôn
     * được nhận (A6/A7: không đổi status, ghi chú vẫn lưu và quản lý vẫn được báo — AC11). Viết tay, cùng lý do trên.
     */
    public static final Set<String> CLIENT_ROUND_STATUSES = Set.of(
            TaskStatusCatalog.REVIEW_A5, TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7);

    private PortalDerive() {
    }

    /**
     * A10 — task có đang ở pha mà portal mời khách bấm Approve / Request changes không ({@link #DECISION_STATUSES}). Xem
     * javadoc class về việc vì sao không dùng công thức của diagram, và vì sao không dùng CLIENT_FACING.
     */
    public static boolean isClientFacingPhase(String status) {
        return status != null && DECISION_STATUSES.contains(status);
    }

    /**
     * §9.3 "Chỉ chấp nhận khi link do admin mở cho khách" — task đã được đưa tới tay khách: đang ở một vòng khách
     * ({@link #CLIENT_ROUND_STATUSES}), hoặc vẫn mang dấu của khách ({@code clientReview}: đã gửi, đã duyệt, đã yêu cầu sửa —
     * kể cả khi quản lý tự kéo task sang trạng thái khác, AC12, hoặc đã Hoàn tất, AC17). Một bản mới thu hồi link (V7) xoá
     * dấu đó, nên task bị thu hồi về A2 KHÔNG còn nhận quyết định. Task đã huỷ/lưu trữ: không bao giờ.
     */
    public static boolean wasSentToClient(String status, String clientReview, boolean archived) {
        if (archived || status == null || TaskStatusCatalog.CANCELLED_ANY.contains(status)) {
            return false;
        }
        return CLIENT_ROUND_STATUSES.contains(status) || clientReview != null;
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
