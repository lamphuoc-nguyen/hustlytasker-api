package xyz.hustlytasker.analytics.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * P4 {@code B4} (+ {@code G3}) — thân của {@code POST /api/v1/presence/heartbeat}.
 *
 * <h2>Vì sao KHÔNG có trường {@code userId}</h2>
 * msg#5 của sequence diagram ghi nguyên văn <i>"{@code getSession} — bỏ qua arg client"</i>: hệ cũ
 * khai {@code pingHeartbeat(status, _currentUserId?)} nhưng đã <b>bỏ qua</b> tham số thứ hai sau
 * bản vá {@code AUDIT R1 — HIGH fix #16} ({@code tracking-actions.ts:79-84}) — trước đó id người
 * dùng lấy thẳng từ client, tức <i>bất kỳ ai cũng giả mạo được hiện diện và hàng Session của bất kỳ
 * ai</i>. Bản port đi xa hơn một bước, đúng khuôn {@code UpdateMyProfileRequest} của P8:
 * <b>không có tham số để mà bỏ qua</b>. {@code userId} luôn đến từ {@code SecurityContext}.
 *
 * <h2>{@code status} là chuỗi, và chỉ hai giá trị được nhận</h2>
 * {@code ONLINE} hoặc {@code AWAY} — xem {@code PresenceStatus}. Gửi {@code BUSY}/{@code OFFLINE}
 * (hai dead state, {@code P4-5}) hoặc bất kỳ chuỗi nào khác sẽ nhận
 * {@code PRESENCE_STATUS_INVALID}, không phải một lần ghi im lặng.
 *
 * <p>Không dùng kiểu enum ở đây có chủ đích: một chuỗi lạ phải trả về mã lỗi nghiệp vụ nói rõ giá
 * trị nào được chấp nhận, chứ không phải lỗi giải mã JSON chung chung của Jackson.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class HeartbeatRequest {

    @NotBlank
    private String status;

    /**
     * {@code G3} — id phiên PHÂN TÍCH của trình duyệt. <b>Không bắt buộc.</b>
     *
     * <p>msg#8 vẽ {@code opt [có cookie tracking_session_id] → session.upsert(ip country city
     * endTime)}: nhánh này là <b>tuỳ chọn</b> ở hệ cũ và giữ nguyên là tuỳ chọn ở đây. Thiếu trường
     * này thì nhịp tim vẫn ghi bình thường, chỉ không có phiên phân tích nào được cập nhật.
     *
     * <p><b>Vì sao client cấp id thay vì server sinh:</b> đây là một id sống qua nhiều request và
     * nhiều tab của CÙNG một lượt duyệt — hệ cũ đặt nó bằng cookie {@code tracking_session_id}
     * (UUID, 30 phút, {@code middleware.ts:151-158}). Một API không cookie thì client là nơi duy
     * nhất giữ được nó. Đổi sang server-sinh sẽ là một khái niệm khác hẳn (server phải phát id rồi
     * client phải lưu), tức đổi hợp đồng chứ không phải siết bảo mật.
     *
     * <p><b>{@code @Pattern} UUID không phải trang trí.</b> Khoá chính của bảng là {@code text}, nên
     * không có ràng buộc nào ở tầng DB ngăn một chuỗi tuỳ ý dài 10 KB trở thành id. Ràng buộc ở đây
     * là thứ duy nhất giữ khoá đó ở đúng hình dạng hệ cũ sinh ra.
     *
     * <p>⚠️ Quyền sở hữu hàng được kiểm ở tầng service, KHÔNG ở đây — xem
     * {@code PresenceServiceImpl.upsertAnalyticsSession} ({@code P4-27}).
     */
    @Pattern(regexp = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
            message = "trackingSessionId phải là UUID")
    private String trackingSessionId;
}
