package xyz.hustlytasker.analytics.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.analytics.dto.response.LeaderboardEntryResponse;
import xyz.hustlytasker.analytics.service.LeaderboardService;
import xyz.hustlytasker.common.dto.response.ApiResponse;

import java.util.List;

/**
 * P4 Giai đoạn C — bảng vàng leaderboard. Đường dẫn theo khuôn {@code /api/v1/workspaces/{workspaceId}/...}
 * của {@code PayrollController} (F13), không theo {@code /api/v1/presence} của Giai đoạn B — bảng này
 * SCOPED theo workspace ngay từ tham số, khác {@code UserPresence} vốn khoá theo {@code userId} và đọc
 * profile từ JWT.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Leaderboard API", description = "P4 · Bảng vàng leaderboard theo doanh thu")
public class LeaderboardController {

    private final LeaderboardService leaderboardService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/leaderboard")
    @Operation(
            summary = "C1-C4: top 10 theo doanh thu ↓ → số task ↓ → tên ↑ (không hạng, Q-P4-1 = a)",
            description = """
                    Guard MEMBER — mọi thành viên workspace xem được, không riêng ADMIN (đúng hệ cũ:
                    `Leaderboard.tsx` hiện ở cả trang dashboard, admin lẫn editor).

                    Mỗi hàng gồm ba con số doanh thu (`revenue`/`pendingRevenue`/`tentativeRevenue`) và
                    `taskCount`, KHÔNG có hạng. Kết quả cache 24 giờ theo workspace và kỳ; dùng
                    `POST .../leaderboard/refresh` để buộc tính lại.

                    Round B (2026-10-13): `periodId` tuỳ chọn — chỉ cộng task của kỳ lương đó. Không truyền ⇒ kỳ OPEN
                    mới nhất; không có kỳ OPEN ⇒ kỳ LOCKED/CLOSED mới nhất; workspace chưa có kỳ nào ⇒ cả workspace.
                    `periodId=all` ⇒ cả workspace. Kỳ không thuộc workspace ⇒ 404 / 1603.

                    Video review R2 (SPEC.md §3.2): guard = the caller's VIEW_ANALYTICS ∩ `clientId` / `projectFolderId`
                    (OFF or outside ⇒ 403 / 1615; an Editor sees only their own row). The three sums are pay: shown only
                    under VIEW_MONEY (their own row always); otherwise null and the board ranks by task count.""")
    public ResponseEntity<ApiResponse<List<LeaderboardEntryResponse>>> getLeaderboard(
            @PathVariable String workspaceId,
            @RequestParam(required = false) String periodId,
            @RequestParam(required = false) Integer clientId,
            @RequestParam(required = false) String projectFolderId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(
                leaderboardService.getLeaderboard(userId, workspaceId, periodId, clientId, projectFolderId).items()));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/leaderboard/refresh")
    @Operation(
            summary = "C5/C6: xoá cache của workspace này, cooldown 30 giây",
            description = """
                    Guard MEMBER ngay dòng đầu — hệ cũ từng để đây là server action công khai không cần
                    tài khoản (vá ở SWEEP-2026-07-30). Vượt cooldown 30 giây trả mã lỗi RIÊNG
                    (`LEADERBOARD_REFRESH_COOLDOWN`), không phải 429 dùng chung — để client hiện đúng
                    toast "đang chờ 30 giây" như hệ cũ thay vì một lỗi đỏ.

                    Chỉ đánh dấu cache cũ, KHÔNG tính lại ngay — lượt đọc kế tiếp của
                    `GET .../leaderboard` mới tính lại. Round B: xoá bảng của MỌI kỳ trong workspace (và bảng cả
                    workspace).""")
    public ResponseEntity<ApiResponse<Void>> refresh(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        leaderboardService.refresh(userId, workspaceId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
