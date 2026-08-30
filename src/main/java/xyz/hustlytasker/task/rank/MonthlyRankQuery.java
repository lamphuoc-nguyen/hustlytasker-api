package xyz.hustlytasker.task.rank;

/**
 * D1 (F13 checklist, 2026-08-30) — port phía {@code task}. {@code MonthlyRank} thật (14 cột) đã dời
 * sang module {@code payroll}, module duy nhất ghi vào nó; {@code task} chỉ khai báo interface một
 * phương thức này, {@code payroll} cung cấp bean implement (xem
 * {@code xyz.hustlytasker.payroll.rank.MonthlyRankQueryAdapter}). Cạnh biên dịch DUY NHẤT là
 * {@code payroll -> task::rank} — không có cạnh ngược, nên không đóng vòng
 * {@code payroll <-> task} dù {@code payroll} cần đọc {@code Task} (doanh thu theo assignee) và
 * {@code task} cần đọc rank mới nhất (hai guard Rank D dưới đây).
 *
 * <p>Đây là dependency-inversion port ĐẦU TIÊN của dự án — xem thêm
 * {@code task/rank/package-info.java}. KHÔNG "đơn giản hoá" bằng cách xoá interface này và cho
 * {@code payroll} implement thẳng trong package {@code task.rank}: đó chính là vòng lặp mà pattern
 * này tồn tại để tránh.
 *
 * <p>Hai call site: {@code TaskServiceImpl.assignTask} (F04 C1) và
 * {@code TaskMarketplaceServiceImpl.claim} (F05 A8) — cả hai chặn assignee có rank mới nhất là
 * {@code "D"} (so sánh {@code equalsIgnoreCase}, giữ nguyên hành vi trước khi port này tồn tại).
 */
public interface MonthlyRankQuery {

    /**
     * Rank chữ cái mới nhất (S/A/B/C/D/UNRANKED) của {@code userId} trong {@code workspaceId}, hoặc
     * {@code null} nếu chưa có dòng rank nào — giữ nguyên ngữ nghĩa {@code Optional.orElse(null)} mà
     * hai call site đã dùng trước khi port này tồn tại.
     */
    String latestRankFor(String userId, String workspaceId);
}
