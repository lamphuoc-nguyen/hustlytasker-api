package xyz.hustlytasker.analytics.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * P4 Giai đoạn E ({@code E1}/{@code E3}) — hai con số trên đầu trang hồ sơ nhân sự
 * ({@code getUserPerformanceScore}).
 *
 * <h2>Đúng HAI trường, và cả hai lần "thiếu" đều có chủ đích</h2>
 * <ul>
 *   <li><b>Không {@code errorRate}, không {@code rank}</b> — {@code Q-P4-1} = (a). Hệ cũ gỡ cả hai
 *       ngày 2026-07-31 và ghi lại lý do ngay tại chỗ: hạng ở đây được TỰ TÍNH LẠI từ
 *       {@code errorRate} sống, không đọc bảng {@code MonthlyRank}, và dùng ngưỡng khác hai bản sao
 *       còn lại — cùng một người hiện hai hạng ở hai màn hình. Diagram vẫn vẽ chúng (msg#22, msg#37);
 *       diagram <b>mô tả quá khứ</b>.</li>
 *   <li><b>Không {@code username}/{@code avatarUrl}</b> — hệ cũ chỉ trả hai con số; trang staff lấy
 *       thông tin người từ nguồn khác. Thêm vào đây là mở rộng bề mặt API mà không màn hình nào
 *       hỏi.</li>
 * </ul>
 *
 * <h2>⚠️ {@code totalPenalty} ở đây KHÔNG cộng khớp với bản chi tiết</h2>
 * Nó là {@code SUM(calculatedScore)} trên MỌI dòng lỗi, không lọc {@code ErrorDictionary.isActive} —
 * cùng phe với cột "Tổng Lỗi" của bảng tổng hợp ({@code D3}), trong khi
 * {@code GET .../error-details} chỉ duyệt các mã còn hiệu lực. Xem {@code P4-21}: hành vi đang chạy,
 * cố ý không sửa vì "sửa cho khớp" là một quyết định sản phẩm.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserPerformanceResponse {

    /** Số task {@code Hoàn tất} + {@code Revision} được giao cho người này trong workspace. */
    private long taskCount;

    /** Tổng điểm phạt thô — KHÔNG phải tỉ lệ, không phải hạng. */
    private long totalPenalty;
}
