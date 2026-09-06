package xyz.hustlytasker.analytics.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * P4 Giai đoạn C — một hàng của bảng vàng (top 10, đã sắp xếp).
 *
 * <h2>Tên hiển thị: {@code displayName} → {@code nickname} → {@code username}</h2>
 * Lấy đúng thứ tự của hệ cũ ({@code Leaderboard.tsx}, `[L17]`):
 * {@code u.displayName?.trim() || u.nickname?.trim() || u.username}. ⚠️ <b>KHÁC với bảng "đang
 * online"</b> của Giai đoạn B ({@code nickname → username → "Unknown"}, xem
 * {@code LivePresenceResponse}) — hai màn hình, hai luật đặt tên, cùng lớp bài học
 * {@code P8-9}/{@code P4-12}: đừng "thống nhất cho gọn".
 *
 * <h2>Ba con số doanh thu, cả ba đều hiện trên hệ cũ ({@code P4-14})</h2>
 * {@code revenue} (đã hoàn tất — {@code COMPLETED} + {@code REVISION}, xem
 * {@code TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES}), {@code pendingRevenue} (đang chờ —
 * {@code TaskStatusCatalog.SALARY_PENDING}), {@code tentativeRevenue = revenue + pendingRevenue}.
 * Diagram chỉ vẽ 0/3.
 *
 * <h2>KHÔNG có trường hạng</h2>
 * {@code Q-P4-1} = (a): hạng S/A/B/C/D đã bị hệ cũ gỡ bỏ 2026-07-31, không port lại.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LeaderboardEntryResponse {

    private String userId;

    /** Tên hiển thị đã áp luật {@code displayName → nickname → username}. */
    private String username;

    private String avatarUrl;

    /** Doanh thu đã hoàn tất ({@code COMPLETED} + {@code REVISION}). */
    private BigDecimal revenue;

    /** Doanh thu đang chờ ({@code TaskStatusCatalog.SALARY_PENDING}). */
    private BigDecimal pendingRevenue;

    /** {@code revenue + pendingRevenue}. */
    private BigDecimal tentativeRevenue;

    /** Số task đã hoàn tất/revision — dùng để phá hoà bậc hai khi doanh thu bằng nhau. */
    private long taskCount;
}
