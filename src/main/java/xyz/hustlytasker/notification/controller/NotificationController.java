package xyz.hustlytasker.notification.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.util.IpUtil;
import xyz.hustlytasker.notification.dto.request.UnsubscribeNotificationRequest;
import xyz.hustlytasker.notification.dto.request.UpdateNotificationPreferenceRequest;
import xyz.hustlytasker.notification.dto.response.NotificationListResponse;
import xyz.hustlytasker.notification.dto.response.NotificationPreferenceResponse;
import xyz.hustlytasker.notification.dto.response.NotificationResponse;
import xyz.hustlytasker.notification.dto.response.NotificationUnsubscribePreviewResponse;
import xyz.hustlytasker.notification.service.NotificationActionsService;

import java.util.Map;

/**
 * F12 Giai đoạn C — controller ĐẦU TIÊN của module {@code notification}.
 *
 * <p>Tất cả trừ hai route cuối đều xác thực bằng JWT thường và lấy {@code userId} từ
 * {@code @AuthenticationPrincipal}, KHÔNG nhận nó qua path/query: một thông báo thuộc về một người, và
 * người gọi không bao giờ được tự khai mình là ai.
 *
 * <h2>Huỷ nhận email: GET xem trước, POST mới huỷ — cố ý LỆCH khỏi diagram</h2>
 * Sequence msg#69-72 vẽ một {@code GET /api/unsubscribe?token=} vừa xác minh token vừa
 * {@code upsert(emailEnabled=false)} rồi trả trang HTML. Hai route dưới đây tách việc đó làm đôi, và đây
 * là một sai lệch CÓ CHỦ ĐÍCH so với nguồn sự thật, ghi lại thay vì làm im lặng:
 * <ul>
 *   <li><b>Dự án đã có tiền lệ ngược lại và nó là một quyết định của user</b> — F08 D3 (2026-08-26),
 *       {@code GuestShareController}: "GET không được có tác dụng phụ", chính xác vì một số email client
 *       và cổng quét thư TỰ NẠP TRƯỚC mọi link trong thư. Một {@code GET} đổi trạng thái sẽ huỷ nhận
 *       thư hộ người ta trước khi họ kịp đọc lá thư đó.</li>
 *   <li>F12 gửi thư định kỳ (digest theo giờ/ngày), tức bề mặt bị prefetch còn LỚN hơn F08 chứ không
 *       nhỏ hơn.</li>
 *   <li>Link trong thư trỏ tới TRANG {@code /notifications/unsubscribe} của frontend (xem
 *       {@code NotificationEmailGateImpl.buildUnsubscribeUrl}), không phải thẳng vào API — trang đó gọi
 *       GET để hiện trạng thái rồi gọi POST khi người dùng bấm nút.</li>
 * </ul>
 * Cái KHÔNG lệch: token vẫn là JWT tự mang quyền, không cần session ({@code route.ts:41 - token JWT là
 * auth, không cần session} của chính diagram), và cả hai route đều công khai.
 *
 * <p>Hai route công khai đó PHẢI có mặt ở CẢ {@code SecurityConfig.publicPaths} lẫn
 * {@code csrf.ignoringRequestMatchers} — bài học F06 E1 / F08 A6 / F09 B6: thiếu vế CSRF thì POST ăn
 * 403 rỗng và người debug đi tìm lỗi ở tầng token.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Notification API", description = "F12: chuông thông báo, tuỳ chọn nhận email, huỷ nhận email")
public class NotificationController {

    private final NotificationActionsService notificationActionsService;
    private final RateLimitService rateLimitService;

    // ==================================================== Cụm 2 — chuông (msg#29-42)

    @GetMapping("/api/v1/notifications")
    @Operation(summary = "F12: danh sách thông báo của chính mình, phân trang theo con trỏ (keyset)")
    public ResponseEntity<ApiResponse<NotificationListResponse>> getNotifications(
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false, defaultValue = "20") int limit,
            @RequestParam(required = false, defaultValue = "false") boolean unreadOnly,
            @RequestParam(required = false, defaultValue = "false") boolean archivedOnly
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                notificationActionsService.getNotifications(userId, cursor, limit, unreadOnly, archivedOnly)));
    }

    @GetMapping("/api/v1/notifications/unread-count")
    @Operation(summary = "F12: số thông báo chưa đọc — chuông poll 30 giây một lần (msg#29-32)")
    public ResponseEntity<ApiResponse<Map<String, Long>>> getUnreadCount(
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                Map.of("unreadCount", notificationActionsService.getUnreadCount(userId))));
    }

    @PatchMapping("/api/v1/notifications/{id}/read")
    @Operation(summary = "F12: đánh dấu một thông báo đã đọc (404 đồng nhất nếu là của người khác)")
    public ResponseEntity<ApiResponse<NotificationResponse>> markRead(
            @PathVariable String id,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(notificationActionsService.markRead(userId, id)));
    }

    @PostMapping("/api/v1/notifications/read-all")
    @Operation(summary = "F12: đánh dấu đã đọc toàn bộ (msg#39-41)")
    public ResponseEntity<ApiResponse<Map<String, Integer>>> markAllRead(
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                Map.of("updated", notificationActionsService.markAllRead(userId))));
    }

    @PostMapping("/api/v1/notifications/{id}/archive")
    @Operation(summary = "F12: lưu trữ một thông báo — đặt luôn isRead=true (state diagram §4)")
    public ResponseEntity<ApiResponse<NotificationResponse>> archive(
            @PathVariable String id,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(notificationActionsService.archive(userId, id)));
    }

    @DeleteMapping("/api/v1/notifications/archived")
    @Operation(summary = "F12: dọn sạch mục đã lưu trữ — XOÁ CỨNG, không khôi phục được")
    public ResponseEntity<ApiResponse<Map<String, Integer>>> clearArchived(
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                Map.of("deleted", notificationActionsService.clearAllArchived(userId))));
    }

    // ==================================================== Cụm 3 — preference (msg#43-47)

    @GetMapping("/api/v1/notifications/preferences")
    @Operation(summary = "F12: tuỳ chọn nhận email của chính mình (chưa từng đặt thì trả mặc định, không 404)")
    public ResponseEntity<ApiResponse<NotificationPreferenceResponse>> getPreferences(
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(notificationActionsService.getPreferences(userId)));
    }

    @PatchMapping("/api/v1/notifications/preferences")
    @Operation(summary = "F12: đổi tuỳ chọn nhận email — null nghĩa là giữ nguyên, clearQuietHours=true để xoá giờ im lặng")
    public ResponseEntity<ApiResponse<NotificationPreferenceResponse>> updatePreferences(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody UpdateNotificationPreferenceRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                notificationActionsService.updatePreferences(userId, request)));
    }

    // ==================================================== Cụm 4 — huỷ đăng ký (msg#69-72), CÔNG KHAI

    @GetMapping("/api/v1/notifications/unsubscribe")
    @Operation(summary = "F12: XEM TRƯỚC, không đổi gì. GET không được có tác dụng phụ — xem POST bên dưới.")
    public ResponseEntity<ApiResponse<NotificationUnsubscribePreviewResponse>> previewUnsubscribe(
            @RequestParam String token,
            HttpServletRequest httpRequest
    ) {
        requireUnsubscribeRateLimit(httpRequest);
        return ResponseEntity.ok(ApiResponse.success(notificationActionsService.previewUnsubscribe(token)));
    }

    @PostMapping("/api/v1/notifications/unsubscribe")
    @Operation(summary = "F12: huỷ nhận email thật (msg#71). Bấm lại link cũ lần nữa vẫn 200, không phải lỗi.")
    public ResponseEntity<ApiResponse<NotificationPreferenceResponse>> unsubscribe(
            @Valid @RequestBody UnsubscribeNotificationRequest request,
            HttpServletRequest httpRequest
    ) {
        requireUnsubscribeRateLimit(httpRequest);
        // Token trong BODY, không phải query string — cùng lý do F08 D3: giữ nó khỏi access log của
        // Caddy và khỏi header Referer khi trang xác nhận điều hướng tiếp.
        return ResponseEntity.ok(ApiResponse.success(
                notificationActionsService.unsubscribeByToken(request.getToken())));
    }

    /**
     * Rate limit theo IP trên CẢ hai route công khai. Không phải để bảo vệ một tài sản — thứ token này
     * cho phép là tắt email của chính chủ nhân nó — mà để chặn việc quét chữ ký hàng loạt, đúng như
     * javadoc {@code NotificationUnsubscribeTokenUtil} đã ghi.
     */
    private void requireUnsubscribeRateLimit(HttpServletRequest httpRequest) {
        if (!rateLimitService.isNotificationUnsubscribeAllowed(IpUtil.extractClientIp(httpRequest))) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }
}
