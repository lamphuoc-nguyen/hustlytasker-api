package xyz.hustlytasker.portal.util;

/**
 * Trạng thái mà CLIENT PORTAL hiển thị — suy ra từ ({@code Task.status}, {@code clientReview},
 * {@code isArchived}), không phải một cột nào trong DB.
 *
 * <p>Đây là <b>mã ổn định cho API</b>, không phải chữ hiển thị. Từ vựng nội bộ (A2…A7, "Đang thực hiện",
 * "Revision") cố ý bị gộp lại: khách không cần biết task đang ở pha nội bộ nào, và để lộ ra là rò rỉ quy
 * trình làm việc của team. Xem {@link PortalDerive} về việc vì sao không có method sinh nhãn chữ.
 */
public enum PortalTaskStatus {
    /** Mọi pha nội bộ gộp làm một. */
    IN_PROGRESS,
    /** Đang chờ khách bấm Approve / Request changes — "AWAITING" của diagram, giá trị SUY RA. */
    AWAITING_REVIEW,
    /** Khách đã duyệt, hoặc task đã Hoàn tất (msg#19 coi hai thứ này là một). */
    APPROVED,
    /** Khách đã yêu cầu chỉnh sửa. */
    CHANGES_REQUESTED,
    /** Task đã huỷ/lưu trữ. Chỉ hiện nếu khách từng hành động — xem PortalDerive.isVisibleToClient. */
    CLOSED
}
