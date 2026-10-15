package xyz.hustlytasker.analytics.service;

import xyz.hustlytasker.analytics.dto.response.LeaderboardEntryResponse;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;

import java.util.List;

/**
 * P4 Giai đoạn C — bảng vàng leaderboard của một workspace.
 */
public interface LeaderboardService {

    /**
     * Round B (plan §4.6) — a board and the payroll period it covers ({@code period.periodId() == null} ⇒ the whole workspace).
     * The REST route returns {@link #items()} only (unchanged shape); MCP's {@code get_leaderboard} also names the period.
     */
    record LeaderboardReport(PayrollPeriodQuery.ReportScope period, List<LeaderboardEntryResponse> items) {
    }

    /**
     * {@code C1}–{@code C4} — top 10, doanh thu ↓ → số task ↓ → tên ↑ ({@code Q-P4-1} = (a), không
     * hạng). Đọc cache Redis trước ({@code C4}, TTL 24h); cache miss mới tính lại và ghi cache.
     *
     * <p><b>Round B:</b> theo kỳ lương — {@code periodId}, hoặc kỳ mặc định ({@code PayrollPeriodQuery.reportScope}: OPEN mới
     * nhất, rồi LOCKED/CLOSED mới nhất, không có kỳ nào ⇒ cả workspace); {@code "all"} ⇒ cả workspace. Khoá cache mang kỳ ĐÃ
     * resolve ({@code leaderboard:{workspaceId}:{periodId}}, cả workspace: {@code leaderboard:{workspaceId}}), nên không bao giờ
     * trả bảng của kỳ này cho kỳ khác. Kỳ lạ / của workspace khác ⇒ 404 / 1603 (sau kiểm quyền, trước khi đọc cache).
     *
     * @param callerUserId người gọi, từ {@code SecurityContext}
     * @param workspaceId  workspace cần xem bảng vàng — người gọi phải là member (mọi role), đúng hệ
     *                     cũ ({@code Leaderboard.tsx} hiện ở cả trang dashboard, admin lẫn editor)
     * @param periodId     kỳ cần xem; {@code null}/rỗng = mặc định, {@code "all"} = cả workspace
     */
    default LeaderboardReport getLeaderboard(String callerUserId, String workspaceId, String periodId) {
        return getLeaderboard(callerUserId, workspaceId, periodId, null, null);
    }

    /**
     * Video review R2 (SPEC.md §3.2): the board inside the caller's VIEW_ANALYTICS scope ∩ the project / subfolder viewed
     * (1615 when OFF or outside the grant). The three pay sums are other people's wages — money: shown only where the
     * caller's VIEW_MONEY covers them; the caller's own row keeps their own pay. Without money the board ranks by task count,
     * so the order never leaks what the figures hide.
     */
    LeaderboardReport getLeaderboard(String callerUserId, String workspaceId, String periodId, Integer clientId,
                                     String projectFolderId);

    /**
     * {@code C5}/{@code C6} — nút "Làm mới": xoá cache của ĐÚNG workspace này (round B: bảng của MỌI kỳ của workspace và bảng cả
     * workspace), không tính lại ngay (đúng ngữ nghĩa {@code revalidateTag} của hệ cũ — lượt đọc kế tiếp mới tính lại).
     * Cooldown 30 giây theo workspace, {@code LEADERBOARD_REFRESH_COOLDOWN} nếu đang trong cửa sổ.
     */
    void refresh(String callerUserId, String workspaceId);
}
