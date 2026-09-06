package xyz.hustlytasker.analytics.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.analytics.dto.request.TrackEventsRequest;
import xyz.hustlytasker.analytics.dto.response.EventLogResponse;
import xyz.hustlytasker.analytics.dto.response.SessionTrendResponse;
import xyz.hustlytasker.analytics.service.TrackingService;
import xyz.hustlytasker.common.dto.response.ApiResponse;

import java.util.List;

/**
 * P4 Giai đoạn F — đo lường hành vi ({@code trackEvent} + ba màn hình phân tích lượt dùng).
 *
 * <h2>⚠️ Đường dẫn KHÔNG mang {@code workspaceId}, khác hẳn {@code AnalyticsController}</h2>
 * Hai cụm trong CÙNG một diagram có hai trục tenant khác nhau, và đó là sự thật của hệ cũ chứ không
 * phải một lượt quên: cụm {@code AnalyticsActions} (Giai đoạn D/E) nhận {@code workspaceId} làm tham
 * số và gate {@code verifyWorkspaceAccess(ADMIN)}; cụm {@code TrackingActions} (Giai đoạn B và F)
 * lấy {@code sessionProfileId} <b>từ phiên</b> và không nhận tham số tenant nào. Bản port giữ nguyên
 * hình dạng đó — nghĩa là <b>không có tham số nào để trỏ sang tenant khác</b>, cùng lá chắn mà
 * {@code PresenceController} dựng.
 *
 * <h2>Ba đường đọc trả DANH SÁCH RỖNG khi không đủ điều kiện, không phải 403</h2>
 * Chưa chọn profile, hoặc người gọi là tài khoản khách hàng ({@code AUDIT HT-034}). Đây là hành vi
 * của hệ cũ và là <b>hành vi guard</b> — khác hẳn việc nuốt lỗi DB thành mảng rỗng (msg#19), thứ
 * {@code D4} cấm port vì nó biến "hệ thống hỏng" thành "không có dữ liệu".
 */
@RestController
@RequestMapping("/api/v1/analytics")
@RequiredArgsConstructor
@Tag(name = "Tracking API", description = "P4 · Đo lường hành vi (ghi sự kiện + ba màn hình phân tích lượt dùng)")
public class TrackingController {

    private final TrackingService trackingService;

    @PostMapping("/events")
    @Operation(
            summary = "F1: Ghi một LÔ sự kiện đo lường",
            description = """
                    Thân request gồm `trackingSessionId` (UUID của lượt duyệt hiện tại) và `events`
                    — một mảng **1–50** phần tử, mỗi phần tử có `eventType`, `featureName` và
                    `metadata` tuỳ chọn.

                    Client tự gom rồi gửi theo lô; server **không** giữ bộ đệm nào trong bộ nhớ.
                    Không có endpoint "ghi buffer": không có buffer để ghi.

                    Phiên phải **đã tồn tại** (tạo bởi một lượt gửi nhịp tim có `trackingSessionId`)
                    và phải thuộc về chính người gọi — thiếu phiên trả mã 1248 (404), phiên của
                    người khác trả mã 1247 (403).

                    Trần chống lạm dụng đếm theo **số sự kiện**, không theo số request. Vượt trần
                    trả 429. `metadata` vượt 4 KB sau khi tuần tự hoá trả mã 1249.

                    ⚠️ `metadata` **không bao giờ được trả lại** ở bất kỳ endpoint đọc nào.""")
    public ResponseEntity<ApiResponse<Integer>> trackEvents(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody TrackEventsRequest request) {
        return ResponseEntity.ok(ApiResponse.success(trackingService.trackEvents(userId, request)));
    }

    @GetMapping("/session-trends")
    @Operation(
            summary = "F5: Số phiên truy cập theo giờ, 24 giờ gần nhất",
            description = """
                    Trả về **đúng 24** phần tử `{ time, sessions }`, nhãn dạng `HH:00`. Cột đầu tiên
                    là giờ của 24 giờ trước (trục xoay theo thời điểm gọi), và một giờ không có phiên
                    nào vẫn hiện thành cột giá trị 0 chứ không biến mất khỏi trục.

                    Chỉ tính phiên của profile đang chọn. Trả về **danh sách rỗng** (không phải lỗi)
                    nếu người gọi chưa chọn profile hoặc là tài khoản khách hàng.""")
    public ResponseEntity<ApiResponse<List<SessionTrendResponse>>> getSessionTrends(
            @AuthenticationPrincipal(expression = "id") String userId,
            @AuthenticationPrincipal(expression = "activeProfileId") String activeProfileId) {
        return ResponseEntity.ok(ApiResponse.success(
                trackingService.getSessionTrends(userId, activeProfileId)));
    }

    @GetMapping("/event-logs")
    @Operation(
            summary = "F5: Nhật ký sự kiện gần nhất của profile đang chọn",
            description = """
                    Mới nhất lên đầu. Mỗi hàng gồm thời điểm, người thực hiện (tên hiển thị theo luật
                    `nickname → username → "Guest"`), ảnh đại diện, loại sự kiện và bối cảnh.

                    `limit` mặc định 20, tối đa 200.

                    ⚠️ **Không** trả `metadata` của sự kiện — cột đó do client khai tự do và không có
                    đường đọc nào.

                    Trả về **danh sách rỗng** nếu người gọi chưa chọn profile hoặc là tài khoản
                    khách hàng.""")
    public ResponseEntity<ApiResponse<List<EventLogResponse>>> getRecentEventLogs(
            @AuthenticationPrincipal(expression = "id") String userId,
            @AuthenticationPrincipal(expression = "activeProfileId") String activeProfileId,
            @RequestParam(defaultValue = "20") int limit) {
        return ResponseEntity.ok(ApiResponse.success(
                trackingService.getRecentEventLogs(userId, activeProfileId, limit)));
    }

    @GetMapping("/friction")
    @Operation(
            summary = "F5: Bản đồ nhiệt điểm ma sát (7 thứ × 24 giờ), 7 ngày gần nhất",
            description = """
                    Ma trận 7 hàng × 24 cột. **Hàng 0 là Chủ nhật** (giữ nguyên cách đánh số của hệ
                    cũ); giao diện tự xoay lại nếu muốn Thứ Hai đứng đầu — server không xoay hộ, vì
                    làm thế sẽ khiến giao diện hiện có xoay hai lần.

                    Mỗi sự kiện cộng một trọng số vào ô (thứ, giờ) của nó: `ERROR` = 10,
                    `REVISION` = 5, còn lại = 1.

                    Trả về **danh sách rỗng** nếu người gọi chưa chọn profile hoặc là tài khoản
                    khách hàng.""")
    public ResponseEntity<ApiResponse<List<List<Integer>>>> getFrictionData(
            @AuthenticationPrincipal(expression = "id") String userId,
            @AuthenticationPrincipal(expression = "activeProfileId") String activeProfileId) {
        return ResponseEntity.ok(ApiResponse.success(
                trackingService.getFrictionData(userId, activeProfileId)));
    }
}
