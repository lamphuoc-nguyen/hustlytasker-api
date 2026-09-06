package xyz.hustlytasker.analytics.service;

import xyz.hustlytasker.analytics.dto.response.LeaderboardEntryResponse;

import java.util.List;

/**
 * P4 Giai đoạn C — bảng vàng leaderboard của một workspace.
 */
public interface LeaderboardService {

    /**
     * {@code C1}–{@code C4} — top 10, doanh thu ↓ → số task ↓ → tên ↑ ({@code Q-P4-1} = (a), không
     * hạng). Đọc cache Redis trước ({@code C4}, TTL 24h); cache miss mới tính lại và ghi cache.
     *
     * @param callerUserId người gọi, từ {@code SecurityContext}
     * @param workspaceId  workspace cần xem bảng vàng — người gọi phải là member (mọi role), đúng hệ
     *                     cũ ({@code Leaderboard.tsx} hiện ở cả trang dashboard, admin lẫn editor)
     */
    List<LeaderboardEntryResponse> getLeaderboard(String callerUserId, String workspaceId);

    /**
     * {@code C5}/{@code C6} — nút "Làm mới": xoá cache của ĐÚNG workspace này (khoá
     * {@code leaderboard:{workspaceId}}), không tính lại ngay (đúng ngữ nghĩa {@code revalidateTag}
     * của hệ cũ — lượt đọc kế tiếp mới tính lại). Cooldown 30 giây theo workspace,
     * {@code LEADERBOARD_REFRESH_COOLDOWN} nếu đang trong cửa sổ.
     */
    void refresh(String callerUserId, String workspaceId);
}
