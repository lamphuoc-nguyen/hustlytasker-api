package xyz.hustlytasker.analytics.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * P4 {@code F1}/{@code F5} — thân của {@code POST /api/v1/analytics/events}.
 *
 * <h2>{@code Q-P4-3} = (a): endpoint nhận MỘT MẢNG, client tự gom</h2>
 * Hệ cũ gom bằng {@code eventBuffer} — một biến <b>cấp module</b> trong tiến trình Next.js, với
 * ngưỡng 5 sự kiện và timeout 1 giây. Đó là chi tiết triển khai của tiến trình đó, <b>không phải hợp
 * đồng giữa client và server</b>, và nó mang sẵn cái tật chính hệ cũ tự thú trong chú thích: <i>"lỗi
 * DB khi flush ⇒ mất cả batch"</i>. Chép bộ đệm đó vào Spring sẽ thêm trạng thái in-memory mà một
 * lượt restart VPS là mất sạch, đổi lấy đúng không gì.
 *
 * <p>Vì thế <b>không có endpoint {@code forceFlush}</b> trong bản port. Nút "Ghi buffer" của hệ cũ
 * ({@code EventLogTable.tsx:63}) gọi {@code forceFlush} để đẩy bộ đệm xuống DB; ở đây không có bộ
 * đệm nào để đẩy, nên nút đó không còn thứ gì để làm. Ghi ra chứ không im lặng bỏ qua.
 *
 * <h2>Trần lô: {@code @Size(max = 50)}</h2>
 * Không phải con số của hệ cũ (nó gom 5) mà là trần <b>chống lạm dụng</b>: một lô không giới hạn là
 * một lượt {@code INSERT} không giới hạn từ một request đã đăng nhập. 50 rộng hơn mười lần nhịp gom
 * thật của client, đủ để không ai gặp nó trong sử dụng bình thường. Trần thứ hai — <b>số sự kiện mỗi
 * phút</b>, không phải số request — nằm ở {@code RateLimitService.isEventTrackingAllowed}
 * ({@code F4}); nếu chỉ đếm request thì 50 sự kiện một lượt biến một trần 60 req/phút thành
 * 3000 hàng/phút/người.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TrackEventsRequest {

    /**
     * Phiên phân tích mà lô sự kiện này thuộc về. <b>Bắt buộc</b> — {@code Event.sessionId} là
     * {@code NOT NULL} với FK, nên không có khái niệm "sự kiện không gắn phiên".
     *
     * <p>Phiên phải <b>đã tồn tại</b> (do một lượt nhịp tim tạo ra, {@code G3}) và phải thuộc về
     * chính người gọi — kiểm ở tầng service, xem {@code P4-27}. Đây cũng là lý do endpoint này
     * <b>không tự tạo phiên</b>: một đường ghi thứ hai vào {@code AnalyticsSession} là chỗ thứ hai
     * phải kiểm quyền sở hữu, và một trong hai sẽ bị quên.
     *
     * <p>Ràng buộc UUID giống hệt {@code HeartbeatRequest.trackingSessionId} và vì cùng lý do (khoá
     * chính là {@code text}, tầng DB không chặn gì) — chỉ khác: ở đây trường là bắt buộc.
     */
    @NotNull
    @Pattern(regexp = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
            message = "trackingSessionId phải là UUID")
    private String trackingSessionId;

    @NotNull
    @NotEmpty(message = "lô sự kiện không được rỗng")
    @Size(max = 50, message = "mỗi lô tối đa 50 sự kiện")
    @Valid
    private List<TrackEventItem> events;
}
