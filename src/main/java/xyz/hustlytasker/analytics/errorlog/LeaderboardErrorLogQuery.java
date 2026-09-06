package xyz.hustlytasker.analytics.errorlog;

import java.util.Set;

/**
 * P4 Giai đoạn C ({@code C2b}) — port phía {@code analytics}. {@code ErrorLog} thật (bảng, entity,
 * repository) sống ở module {@code payroll} (F13); {@code payroll} cung cấp bean implement (xem
 * {@code xyz.hustlytasker.payroll.leaderboard.LeaderboardErrorLogQueryAdapter}). Cạnh biên dịch DUY
 * NHẤT là {@code payroll -> analytics::errorlog} — không có cạnh ngược, nên không đóng vòng
 * {@code analytics <-> payroll} dù {@code analytics} cần đọc {@code ErrorLog} và {@code payroll} cần
 * đọc {@code Task} (qua {@code task::repository}, không qua {@code analytics}).
 *
 * <h2>Vì sao chỉ trả {@code Set<String>}, không trả điểm phạt</h2>
 * Hệ cũ ({@code Leaderboard.tsx}) tính {@code errorLogsAggregate} (SUM {@code calculatedScore} theo
 * {@code userId}) nhưng CHỈ dùng nó để MỞ RỘNG tập {@code userId} đưa vào bảng vàng (người chỉ có lỗi,
 * không có task hoàn tất, vẫn lên bảng với doanh thu 0) — giá trị tổng điểm phạt không bao giờ được
 * đọc lại ở bước hiển thị/sắp xếp, kể từ khi hạng S/A/B/C/D bị gỡ (`Q-P4-1`). Port này giữ ĐÚNG hình
 * dạng đó: chỉ trả về tập {@code userId}, không trả điểm.
 */
public interface LeaderboardErrorLogQuery {

    /**
     * Tập {@code userId} có ít nhất một {@code ErrorLog} trong {@code workspaceId} — dùng để mở rộng
     * tập ứng viên của bảng vàng, KHÔNG dùng để tính điểm hay sắp xếp.
     */
    Set<String> userIdsWithErrorLogs(String workspaceId);
}
