package xyz.hustlytasker.analytics.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.analytics.dto.request.HeartbeatRequest;
import xyz.hustlytasker.analytics.dto.response.LivePresenceResponse;
import xyz.hustlytasker.analytics.service.HeartbeatCommand;
import xyz.hustlytasker.analytics.service.PresenceService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.util.IpUtil;

import java.util.List;

/**
 * P4 Giai đoạn B — hiện diện người dùng.
 *
 * <h2>Vì sao đường dẫn KHÔNG mang {@code workspaceId} lẫn {@code profileId}</h2>
 * {@code UserPresence} khoá theo {@code userId} và không có cột tenant nào ({@code P4-4}); trục
 * tenant duy nhất là {@code User.profileId}. Hệ cũ lấy profile từ <b>phiên</b>
 * ({@code sessionProfileId}), không từ tham số — nên bản port đọc claim {@code activeProfileId}
 * trong JWT. Hệ quả: <b>không có tham số nào để trỏ sang tenant khác</b>, đúng cách
 * {@code UpdateMyProfileRequest} của P8 bỏ hẳn trường {@code userId} thay vì kiểm nó.
 */
@RestController
@RequestMapping("/api/v1/presence")
@RequiredArgsConstructor
@Tag(name = "Presence API", description = "P4 · Hiện diện người dùng (heartbeat + bảng đang online)")
public class PresenceController {

    private final PresenceService presenceService;

    @PostMapping("/heartbeat")
    @Operation(
            summary = "B4: Gửi nhịp tim hiện diện của chính mình (30 giây một lần)",
            description = """
                    Thân request chỉ có `status`, nhận ĐÚNG hai giá trị: `ONLINE` hoặc `AWAY`.
                    Người dùng được xác định từ token, không từ thân request — không có tham số nào
                    để ghi hiện diện thay cho người khác.

                    `BUSY` và `OFFLINE` bị từ chối (mã 1244): chúng có trong kiểu dữ liệu của hệ cũ
                    nhưng không giao diện nào từng gửi, nên đây là hai trạng thái chết.

                    Nhịp gọi của giao diện là 30 giây; trần chống lạm dụng đặt cao hơn hẳn để nhiều
                    tab cùng mở vẫn chạy bình thường. Vượt trần trả 429.

                    ⚠️ Quá 5 phút không có nhịp tim, người dùng bị lọc khỏi bảng "đang online" nhưng
                    trạng thái trong CSDL KHÔNG đổi — không có bước chuyển về `OFFLINE`.

                    **`trackingSessionId` (tuỳ chọn, G3):** UUID của lượt duyệt hiện tại, do client
                    tự giữ (hệ cũ giữ bằng cookie `tracking_session_id`, hạn 30 phút). Có gửi thì
                    phiên phân tích tương ứng được tạo/cập nhật kèm địa chỉ IP (server tự suy ra,
                    không lấy từ header người gọi khai) và thời điểm hoạt động cuối. Không gửi thì
                    nhịp tim vẫn được ghi bình thường.

                    Gửi lên một `trackingSessionId` đang thuộc về người khác trả về mã 1247 (403) —
                    id đó là khoá do client cấp, nên đây là chỗ duy nhất người gọi trỏ được vào dữ
                    liệu của người khác.""")
    public ResponseEntity<ApiResponse<Void>> heartbeat(
            @AuthenticationPrincipal(expression = "id") String userId,
            @AuthenticationPrincipal(expression = "activeProfileId") String activeProfileId,
            @Valid @RequestBody HeartbeatRequest request,
            HttpServletRequest httpRequest) {
        presenceService.heartbeat(new HeartbeatCommand(
                userId,
                activeProfileId,
                request.getStatus(),
                request.getTrackingSessionId(),
                IpUtil.extractClientIp(httpRequest),
                httpRequest.getHeader("User-Agent")));
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/live")
    @Operation(
            summary = "B7: Bảng người đang online của profile đang chọn (cửa sổ 5 phút)",
            description = """
                    Trả về những người có nhịp tim trong 5 phút gần nhất và cùng profile với người
                    gọi, mới nhất lên đầu.

                    Trả về DANH SÁCH RỖNG (không phải lỗi) trong hai trường hợp, đúng như hệ cũ:
                    người gọi chưa chọn profile nào, hoặc người gọi là tài khoản khách hàng
                    (`CLIENT` ở cấp tài khoản hoặc ở cấp profile) — bảng này là dữ liệu nội bộ của
                    nhân sự.

                    Mỗi hàng gồm: userId, tên hiển thị (nickname → username → "Unknown"), ảnh đại
                    diện, role, trạng thái và thời điểm nhịp tim gần nhất.""")
    public ResponseEntity<ApiResponse<List<LivePresenceResponse>>> getLivePresence(
            @AuthenticationPrincipal(expression = "id") String userId,
            @AuthenticationPrincipal(expression = "activeProfileId") String activeProfileId) {
        return ResponseEntity.ok(ApiResponse.success(
                presenceService.getLivePresence(userId, activeProfileId)));
    }
}
