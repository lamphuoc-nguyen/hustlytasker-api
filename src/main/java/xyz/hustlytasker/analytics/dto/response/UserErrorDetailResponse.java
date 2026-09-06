package xyz.hustlytasker.analytics.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * P4 Giai đoạn D ({@code D2b}) — một dòng của bảng "Hồ sơ vi phạm" khi bung một hàng trong bảng phân
 * tích ({@code AnalyticsTable} gọi {@code getUserErrorDetails}).
 *
 * <h2>⚠️ Danh sách trả về là TOÀN BỘ từ điển lỗi, không phải các lỗi người đó đã mắc</h2>
 * Hệ cũ duyệt {@code dict.map(...)} chứ không {@code errorLogsGrouped.map(...)} — mã lỗi nào người
 * này chưa vi phạm vẫn có mặt với {@code totalFrequency = 0} và {@code totalPenalty = 0}. Đó là chủ
 * đích ("đảm bảo mọi loại lỗi đều xuất hiện") và là lý do thứ tự sắp xếp phải đẩy nhóm
 * {@code frequency > 0} lên đầu. Một bản port "chỉ trả lỗi đã mắc cho gọn" sẽ làm biến mất phần lớn
 * bảng mà người dùng đang nhìn.
 *
 * <p><b>Hệ quả cần biết:</b> số dòng của response này là hằng số toàn hệ thống (số mã lỗi còn hiệu
 * lực), không phụ thuộc tenant — {@code ErrorDictionary} là bảng dùng chung ({@code P4-20}).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserErrorDetailResponse {

    /** {@code ErrorDictionary.id}. */
    private String errorId;

    private String code;

    private String description;

    /** {@code SUM(ErrorLog.frequency)} của người này cho mã lỗi này, trong workspace. {@code 0} nếu chưa vi phạm. */
    private long totalFrequency;

    /** {@code SUM(ErrorLog.calculatedScore)} của người này cho mã lỗi này, trong workspace. */
    private long totalPenalty;
}
