package xyz.hustlytasker.analytics.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * P4 Giai đoạn E ({@code E1}) — một NHÓM của màn "Hồ sơ vi phạm": mọi lỗi mà một người bị ghi nhận
 * trên CÙNG một task ({@code getStaffErrorLogsDetail}).
 *
 * <h2>Nhóm theo task, không phải theo mã lỗi</h2>
 * Khác hẳn {@link UserErrorDetailResponse} của Giai đoạn D — cái đó nhóm theo <b>mã lỗi</b> và trả về
 * cả từ điển. Hai màn hình, hai cách cắt cùng một tập dữ liệu; hệ cũ có cả hai và người dùng đọc cả
 * hai. Đừng gộp.
 *
 * <h2>Thứ tự: lỗi mới nhất lên đầu, ở CẢ hai tầng</h2>
 * Hệ cũ duyệt danh sách lỗi đã sắp {@code createdAt} giảm dần rồi dựng {@code Map} theo
 * {@code taskId}, nên thứ tự nhóm = thứ tự task có lỗi mới nhất, và thứ tự {@code errors} bên trong
 * cũng là mới-nhất-trước. Bản port giữ nguyên cả hai, thêm {@code id} làm khoá phá hoà (hệ cũ không
 * có, nên hai lỗi cùng mốc thời gian đổi chỗ tuỳ lượt gọi).
 *
 * <h2>⚠️ {@code clientName}/{@code projectName} nullable, và null là chuyện thường</h2>
 * {@code Task.clientId}/{@code Task.projectId} đều nullable. Hệ cũ chỉ hiện nhãn "Khách:"/"Dự án:"
 * khi có giá trị, nên null ở đây không phải lỗi mà là một task chưa gắn khách/dự án.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class StaffErrorTaskResponse {

    private String taskId;

    private String taskTitle;

    /** {@code null} nếu task chưa gắn khách hàng — xem javadoc lớp. */
    private String clientName;

    /** {@code null} nếu task chưa gắn dự án — xem javadoc lớp. */
    private String projectName;

    /** Mốc thời gian của dòng lỗi MỚI NHẤT trên task này (không phải của cả hồ sơ). */
    private LocalDateTime latestErrorAt;

    /** Tổng điểm phạt của riêng task này. */
    private long totalPenalty;

    /** Mới nhất trước. */
    private List<StaffErrorEntry> errors;

    /** Một dòng {@code ErrorLog} đã được nối tên. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class StaffErrorEntry {

        /** {@code ErrorLog.id} — đây là id mà {@code DELETE .../analytics/error-logs/{id}} nhận. */
        private String id;

        private String errorCode;

        private String errorDescription;

        private long frequency;

        private long penalty;

        /**
         * Tên người phát hiện, luật <b>thứ ba</b> của P4: {@code nickname → username → "Hệ thống"}.
         * ⚠️ KHÁC cả hai luật đã có — {@code displayName → nickname → username} của bảng vàng/bảng
         * phân tích, và {@code nickname → username → "Unknown"} của bảng "đang online". Chỉ khác đúng
         * chuỗi dự phòng so với luật thứ hai, nhưng chuỗi đó là thứ người dùng đọc. Xem {@code P4-17}.
         */
        private String detectedBy;

        private LocalDateTime createdAt;
    }
}
