package xyz.hustlytasker.analytics.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.analytics.dto.response.AnalyticsEntryResponse;
import xyz.hustlytasker.analytics.dto.response.StaffErrorTaskResponse;
import xyz.hustlytasker.analytics.dto.response.UserErrorDetailResponse;
import xyz.hustlytasker.analytics.dto.response.UserPerformanceResponse;
import xyz.hustlytasker.analytics.service.AnalyticsService;
import xyz.hustlytasker.common.dto.response.ApiResponse;

import java.util.List;

/**
 * P4 Giai đoạn D + E — trọn cụm {@code AnalyticsActions} (msg#14–22 tổng hợp, msg#31 theo người).
 *
 * <p>Cùng khuôn đường dẫn {@code /api/v1/workspaces/{workspaceId}/...} với
 * {@link LeaderboardController} — cả cụm này scoped theo workspace ngay từ tham số, khác
 * {@code /api/v1/presence} của Giai đoạn B (khoá theo {@code userId}, đọc profile từ JWT).
 *
 * <p>⚠️ <b>Guard của cụm này KHÔNG giống bảng vàng</b>, và bên trong cụm cũng không đồng nhất:
 * {@code GET .../leaderboard} mở cho mọi {@code MEMBER}; ở đây hai đường cấp workspace
 * ({@code GET .../analytics}, {@code DELETE .../error-logs/{id}}) là {@code ADMIN} thuần, còn ba
 * đường {@code .../users/{targetUserId}/...} là <b>ADMIN HOẶC chính người đó</b>. Ba mức quyền trong
 * CÙNG một diagram — đừng suy mức của một đường từ đường bên cạnh.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Analytics API", description = "P4 · Phân tích hiệu suất nhân sự và sổ ghi lỗi")
public class AnalyticsController {

    private final AnalyticsService analyticsService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/analytics")
    @Operation(
            summary = "D3/D5: bảng phân tích hiệu suất — số task hoàn tất + tổng điểm phạt, guard ADMIN",
            description = """
                    Mỗi hàng: `id`, `username` (displayName → nickname → username), `completedTasks`
                    (status `Hoàn tất` + `Revision`), `totalPenalty` (tổng `ErrorLog.calculatedScore`).

                    KHÔNG có `errorRate` và KHÔNG có hạng S/A/B/C/D — hệ cũ đã gỡ cả hai ngày
                    2026-07-31 theo quyết định của chủ dự án (`Q-P4-1` = a), dù diagram vẫn vẽ chúng.

                    Danh sách gồm mọi người có ít nhất một task hoàn tất HOẶC một dòng sổ lỗi trong
                    workspace, sắp xếp điểm phạt giảm dần rồi tên tăng dần.

                    ⚠️ Khi DB lỗi, endpoint này trả LỖI THẬT chứ không trả mảng rỗng như hệ cũ
                    (`D4` — cố ý lệch diagram msg#19).""")
    public ResponseEntity<ApiResponse<List<AnalyticsEntryResponse>>> getAnalyticsData(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(
                analyticsService.getAnalyticsData(userId, workspaceId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/analytics/users/{targetUserId}/error-details")
    @Operation(
            summary = "D2b: hồ sơ vi phạm của một người — guard ADMIN của workspace HOẶC chính người đó",
            description = """
                    Trả về TOÀN BỘ từ điển mã lỗi còn hiệu lực, mỗi mã kèm `totalFrequency` và
                    `totalPenalty` của người này trong workspace — mã chưa vi phạm vẫn có mặt với
                    giá trị 0, đúng hệ cũ ("đảm bảo mọi loại lỗi đều xuất hiện").

                    Thứ tự: có vi phạm lên trước → tần suất giảm dần → mã lỗi tăng dần.

                    ⚠️ Mã lỗi thuộc một mục từ điển đã bị tắt (`isActive = false`) KHÔNG xuất hiện ở
                    đây, nhưng điểm phạt của nó VẪN nằm trong `totalPenalty` của bảng tổng hợp — hai
                    con số vì thế có thể không cộng khớp nhau (`P4-21`, port nguyên trạng hệ cũ).""")
    public ResponseEntity<ApiResponse<List<UserErrorDetailResponse>>> getUserErrorDetails(
            @PathVariable String workspaceId,
            @PathVariable String targetUserId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(
                analyticsService.getUserErrorDetails(userId, workspaceId, targetUserId)));
    }

    @DeleteMapping("/api/v1/workspaces/{workspaceId}/analytics/error-logs/{errorLogId}")
    @Operation(
            summary = "D6: gỡ một dòng sổ ghi lỗi — guard ADMIN, xoá cứng, có ghi audit",
            description = """
                    Xoá CỨNG một hàng `ErrorLog` thuộc đúng workspace này; hàng của workspace khác và
                    id không tồn tại đều trả `ERROR_LOG_NOT_FOUND` (1246) — không phân biệt, để không
                    xác nhận sự tồn tại của dữ liệu tenant khác.

                    Ghi `analytics.error_log_removed` vào `AuditLog`. Vì hàng bị xoá cứng nên dòng
                    audit là vết DUY NHẤT còn lại: audit hỏng ⇒ cả thao tác rollback (luật P7 F1).""")
    public ResponseEntity<ApiResponse<Void>> removeErrorLog(
            @PathVariable String workspaceId,
            @PathVariable String errorLogId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        analyticsService.removeErrorLog(userId, workspaceId, errorLogId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/analytics/users/{targetUserId}/performance")
    @Operation(
            summary = "E1/E3: hai con số đầu trang hồ sơ nhân sự — guard ADMIN HOẶC chính người đó",
            description = """
                    `taskCount` (status `Hoàn tất` + `Revision`) + `totalPenalty` (tổng
                    `ErrorLog.calculatedScore`). KHÔNG có `errorRate`, KHÔNG có hạng S/A/B/C/D —
                    `Q-P4-1` = (a), hệ cũ đã gỡ cả hai ngày 2026-07-31.

                    ⚠️ `totalPenalty` ở đây KHÔNG lọc mã lỗi đã tắt, nên nó khớp với cột "Tổng Lỗi"
                    của `GET .../analytics` nhưng có thể LỚN HƠN tổng cộng tay các dòng của
                    `GET .../analytics/users/{id}/error-details` (`P4-21`).

                    ⚠️ Khi DB lỗi, endpoint này trả LỖI THẬT. Hệ cũ trả `{taskCount: 0, totalPenalty:
                    0}` — hai con số sai trông hợp lệ, tệ hơn cả mảng rỗng của `D4`.""")
    public ResponseEntity<ApiResponse<UserPerformanceResponse>> getUserPerformanceScore(
            @PathVariable String workspaceId,
            @PathVariable String targetUserId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(
                analyticsService.getUserPerformanceScore(userId, workspaceId, targetUserId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/analytics/users/{targetUserId}/error-logs")
    @Operation(
            summary = "E1: hồ sơ vi phạm nhóm theo task — guard ADMIN HOẶC chính người đó",
            description = """
                    Mọi dòng sổ lỗi của người này trong workspace, **nhóm theo task**: task có lỗi mới
                    nhất đứng đầu, và trong mỗi task các lỗi cũng xếp mới-nhất-trước. Mỗi nhóm mang
                    `taskTitle`, `clientName`/`projectName` (nullable — task chưa gắn khách/dự án),
                    `latestErrorAt` và `totalPenalty` của riêng task đó.

                    `errors[].id` chính là id mà `DELETE .../analytics/error-logs/{id}` nhận.

                    ⚠️ Khác `.../error-details` (Giai đoạn D) ở CÁCH CẮT, không ở nguồn: đó nhóm theo
                    **mã lỗi** và trả cả từ điển kể cả mã chưa vi phạm; đây nhóm theo **task** và chỉ
                    trả những gì đã xảy ra — kể cả lỗi thuộc mã từ điển đã bị tắt (`P4-21`).""")
    public ResponseEntity<ApiResponse<List<StaffErrorTaskResponse>>> getStaffErrorLogsDetail(
            @PathVariable String workspaceId,
            @PathVariable String targetUserId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(
                analyticsService.getStaffErrorLogsDetail(userId, workspaceId, targetUserId)));
    }
}
