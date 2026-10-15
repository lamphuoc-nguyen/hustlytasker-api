package xyz.hustlytasker.analytics.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.analytics.dto.response.AnalyticsEntryResponse;
import xyz.hustlytasker.analytics.dto.response.UserPerformanceResponse;
import xyz.hustlytasker.analytics.service.AnalyticsService;
import xyz.hustlytasker.common.dto.response.ApiResponse;

import java.util.List;

/**
 * P4 Giai đoạn D + E — cụm {@code AnalyticsActions} (msg#14–22 tổng hợp, msg#31 theo người).
 *
 * <p>Cùng khuôn đường dẫn {@code /api/v1/workspaces/{workspaceId}/...} với
 * {@link LeaderboardController} — cả cụm này scoped theo workspace ngay từ tham số, khác
 * {@code /api/v1/presence} của Giai đoạn B (khoá theo {@code userId}, đọc profile từ JWT).
 *
 * <p>⚠️ <b>Guard của cụm này KHÔNG giống bảng vàng</b>: {@code GET .../leaderboard} mở cho mọi {@code MEMBER}; ở đây
 * {@code GET .../analytics} là {@code ADMIN} thuần, còn {@code .../users/{targetUserId}/performance} là <b>ADMIN HOẶC chính
 * người đó</b>.
 *
 * <p><b>Round A2 (owner Q3, 2026-10-12): điểm phạt / sổ ghi lỗi đã gỡ khỏi hệ thống.</b> Ba đường
 * {@code GET .../users/{u}/error-details}, {@code GET .../users/{u}/error-logs} và {@code DELETE .../error-logs/{id}} không còn
 * (404 {@code NOT_FOUND}), và hai đường còn lại không còn trường {@code totalPenalty}. Round E (quyết định 2026-10-13): V86
 * xoá hẳn hai bảng {@code ErrorLog} / {@code ErrorDictionary}.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Analytics API", description = "P4 · Phân tích hiệu suất nhân sự")
public class AnalyticsController {

    private final AnalyticsService analyticsService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/analytics")
    @Operation(
            summary = "D3/D5: Workload — số task hoàn tất của từng người trong phạm vi VIEW_WORKLOAD ∩ project/subfolder (R2)",
            description = """
                    Mỗi hàng: `id`, `username` (displayName → nickname → username), `completedTasks`
                    (status `Hoàn tất`).

                    Round A2 (2026-10-12): KHÔNG còn `totalPenalty` — điểm phạt đã gỡ khỏi hệ thống. Không có
                    `errorRate`, không có hạng S/A/B/C/D.

                    Danh sách gồm mọi người có ít nhất một task hoàn tất trong workspace, sắp xếp số task hoàn tất
                    giảm dần rồi tên tăng dần.

                    ⚠️ Khi DB lỗi, endpoint này trả LỖI THẬT chứ không trả mảng rỗng như hệ cũ
                    (`D4` — cố ý lệch diagram msg#19).

                    Round B (2026-10-13): `periodId` tuỳ chọn — chỉ đếm task của kỳ lương đó. Không truyền ⇒ kỳ OPEN
                    mới nhất; không có kỳ OPEN ⇒ kỳ LOCKED/CLOSED mới nhất; workspace chưa có kỳ nào ⇒ cả workspace.
                    `periodId=all` ⇒ cả workspace. Kỳ không thuộc workspace ⇒ 404 / 1603.

                    Video review R2 (SPEC.md §3.2): guard = VIEW_WORKLOAD of the caller (Owner: whole workspace; Supervisor:
                    managed projects; Editor: own row only), intersected with `clientId` / `projectFolderId` — a location
                    outside the grant, or the view OFF ⇒ 403 / 1615.""")
    public ResponseEntity<ApiResponse<List<AnalyticsEntryResponse>>> getAnalyticsData(
            @PathVariable String workspaceId,
            @RequestParam(required = false) String periodId,
            @RequestParam(required = false) Integer clientId,
            @RequestParam(required = false) String projectFolderId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(
                analyticsService.getAnalyticsData(userId, workspaceId, periodId, clientId, projectFolderId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/analytics/users/{targetUserId}/performance")
    @Operation(
            summary = "E1/E3: con số đầu trang hồ sơ nhân sự — guard ADMIN HOẶC chính người đó",
            description = """
                    `taskCount` (status `Hoàn tất`). Round A2 (2026-10-12): KHÔNG còn `totalPenalty`. Không có
                    `errorRate`, không có hạng S/A/B/C/D.

                    ⚠️ Khi DB lỗi, endpoint này trả LỖI THẬT. Hệ cũ trả `{taskCount: 0}` — một con số sai trông
                    hợp lệ, tệ hơn cả mảng rỗng của `D4`.

                    Round B (2026-10-13): `periodId` tuỳ chọn, cùng luật kỳ mặc định với `GET .../analytics`; response thêm
                    `periodId`, `periodName`, `periodStatus` (null = cả workspace) và `periodDefaulted`.""")
    public ResponseEntity<ApiResponse<UserPerformanceResponse>> getUserPerformanceScore(
            @PathVariable String workspaceId,
            @PathVariable String targetUserId,
            @RequestParam(required = false) String periodId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(
                analyticsService.getUserPerformanceScore(userId, workspaceId, targetUserId, periodId)));
    }
}
