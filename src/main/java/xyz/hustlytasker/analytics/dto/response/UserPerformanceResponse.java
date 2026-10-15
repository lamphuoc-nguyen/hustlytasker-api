package xyz.hustlytasker.analytics.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * P4 Giai đoạn E ({@code E1}/{@code E3}) — con số trên đầu trang hồ sơ nhân sự ({@code getUserPerformanceScore}).
 *
 * <p><b>Round A2 (owner Q3, 2026-10-12):</b> {@code totalPenalty} đã gỡ cùng điểm phạt / sổ ghi lỗi — chỉ còn {@code taskCount}.
 *
 * <h2>Những trường "thiếu" đều có chủ đích</h2>
 * <ul>
 *   <li><b>Không {@code errorRate}, không {@code rank}</b> — {@code Q-P4-1} = (a). Hệ cũ gỡ cả hai
 *       ngày 2026-07-31 và ghi lại lý do ngay tại chỗ: hạng ở đây được TỰ TÍNH LẠI từ
 *       {@code errorRate} sống, không đọc bảng {@code MonthlyRank}, và dùng ngưỡng khác hai bản sao
 *       còn lại — cùng một người hiện hai hạng ở hai màn hình. Diagram vẫn vẽ chúng (msg#22, msg#37);
 *       diagram <b>mô tả quá khứ</b>.</li>
 *   <li><b>Không {@code username}/{@code avatarUrl}</b> — hệ cũ chỉ trả các con số; trang staff lấy
 *       thông tin người từ nguồn khác. Thêm vào đây là mở rộng bề mặt API mà không màn hình nào
 *       hỏi.</li>
 * </ul>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserPerformanceResponse {

    /** Số task {@code Hoàn tất} (spec v2 R10) được giao cho người này trong workspace — trong kỳ {@link #periodId} (round B). */
    private long taskCount;

    /**
     * Round B (plan §4.6): the payroll period the count covers — the requested {@code periodId}, else the default (newest OPEN
     * period, else newest LOCKED/CLOSED). {@code null} = the whole workspace ({@code periodId=all}, or no period exists).
     */
    private String periodId;

    /** The period's name (a label), {@code null} for the whole workspace. */
    private String periodName;

    /** {@code OPEN | LOCKED | CLOSED}, {@code null} for the whole workspace. */
    private String periodStatus;

    /** True when the caller sent no {@code periodId} and the server chose the period (or found none). */
    private boolean periodDefaulted;
}
