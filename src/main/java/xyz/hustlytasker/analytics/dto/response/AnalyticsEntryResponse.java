package xyz.hustlytasker.analytics.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * P4 Giai đoạn D ({@code D3}) — một hàng của bảng phân tích hiệu suất
 * ({@code /admin/analytics} và {@code /mc/analytics} của hệ cũ dùng CÙNG dữ liệu này).
 *
 * <h2>Ba trường: {@code { id, username, completedTasks }}</h2>
 * Round A2 (owner Q3, 2026-10-12): {@code totalPenalty} đã gỡ cùng điểm phạt / sổ ghi lỗi. ⚠️ <b>Không</b> {@code errorRate},
 * <b>không</b> {@code rank} — hai thứ đó bị hệ cũ gỡ bỏ 2026-07-31 và {@code Q-P4-1} = (a) chốt
 * không port lại, dù diagram vẽ chúng ở msg#22. Chú thích ngay tại chỗ trong
 * {@code analytics-actions.ts} nói rõ lý do: hạng ở đó được TỰ TÍNH LẠI từ {@code errorRate} sống,
 * không đọc bảng {@code MonthlyRank}, và dùng ngưỡng khác hai bản sao còn lại — cùng một người hiện
 * hai hạng ở hai màn hình.
 *
 * <h2>⚠️ Tên hiển thị theo luật của MÀN NÀY: {@code displayName → nickname → username}</h2>
 * Giống bảng vàng ({@code [L17]} — cả hai đều là bảng xếp hạng nhân sự), <b>khác</b> bảng "đang
 * online" của Giai đoạn B ({@code nickname → username → "Unknown"}). Xem {@code P4-17}: ba màn hình
 * không có nghĩa là ba luật, nhưng cũng không có nghĩa là một.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AnalyticsEntryResponse {

    /** {@code User.id}. Hệ cũ gọi trường này là {@code id}, không phải {@code userId} — giữ nguyên. */
    private String id;

    /** Tên hiển thị đã áp luật {@code displayName → nickname → username}. */
    private String username;

    /** Số task {@code COMPLETED} (Hoàn tất — spec v2 R10) được giao cho người này trong workspace. */
    private long completedTasks;
}
