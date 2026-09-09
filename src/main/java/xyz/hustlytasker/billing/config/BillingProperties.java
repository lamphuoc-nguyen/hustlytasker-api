package xyz.hustlytasker.billing.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * F17 — khuôn {@code ReviewProperties} ({@code app.review}), prefix {@code app.billing}. Biến môi trường ở
 * {@code env.example}; {@code .env} thật không commit.
 *
 * <p><b>{@code enforcement-start} là CÔNG TẮC TỔNG</b> (A2 → chép từ legacy {@code BILLING_ENFORCEMENT_START}):
 * chưa đặt / chưa tới mốc ⇒ mọi gate CHO QUA và chỉ trả cờ để UI hiện banner đếm ngược; tới mốc ⇒ chặn thật.
 * Đây là cách duy nhất để code lên production TRƯỚC, khoá bật SAU, ở một chỗ — và là cách thực thi "báo trước
 * 30 ngày" (D12: email báo trước cutover). Giá trị là chuỗi ISO-8601 ({@code 2026-11-01T00:00:00}); parse ở
 * tầng service với quy tắc <b>fail-open + log ERROR</b> khi gõ sai — một lỗi chính tả không được khoá nhầm cả
 * hệ thống (legacy {@code enforcementStart()} chọn đúng như vậy, giữ nguyên).
 */
@Component
@ConfigurationProperties(prefix = "app.billing")
@Getter
@Setter
public class BillingProperties {

    /**
     * true ⇒ {@code FakePaymentGateway} (Giai đoạn C1) thay cho Paddle thật. MẶC ĐỊNH {@code true} — khác
     * {@code app.review.mock} (mặc định false, fail-fast khi thiếu credential) có chủ ý: adapter Paddle thật chỉ
     * tồn tại sau khi tài khoản Paddle được duyệt (C2), và trước đó KHÔNG một môi trường nào — kể cả CI — được
     * gọi ra mạng. Production đặt {@code BILLING_MOCK=false} cùng lúc với {@code PADDLE_*}.
     */
    private boolean mock = true;

    /** ISO-8601 local date-time; rỗng = chưa cưỡng chế. Xem javadoc class. */
    private String enforcementStart = "";

    /** D6 / legacy {@code readOnlyGraceDays}: hết hiệu lực ⇒ chỉ-đọc ngần này ngày rồi mới {@code LOCKED}. */
    private int graceDays = 30;

    private Paddle paddle = new Paddle();

    private Webhook webhook = new Webhook();

    /** Cửa sổ sweep (a) của {@code BillingJanitor} — cùng số với {@code app.review.webhook} (F16 D8, diagram 1h..7d). */
    @Getter
    @Setter
    public static class Webhook {
        /** Chưa xử lý mà mới đến dưới ngần này giờ thì bỏ qua lượt này: listener có thể đang chạy dở. */
        private int reenqueueMinAgeHours = 1;
        /** Quá ngần này ngày ⇒ thôi phát lại, log WARN thư chết, GIỮ dòng (bằng chứng một sự kiện tiền nong mất). */
        private int reenqueueMaxAgeDays = 7;
        private int deadLetterLogLimit = 20;
    }

    @Getter
    @Setter
    public static class Paddle {
        /** {@code sandbox} | {@code live}. Sandbox end-to-end là bước bắt buộc của Giai đoạn H. */
        private String environment = "sandbox";
        private String apiKey = "";
        /** Secret của webhook (header {@code Paddle-Signature}, HMAC-SHA256 kèm timestamp) — verify tên ở C2. */
        private String webhookSecret = "";
        /** Lệch quá ngần này giây so với timestamp trong chữ ký ⇒ 401 (chống replay), cùng khuôn Mux. */
        private int webhookToleranceSeconds = 300;
        /**
         * D10 (1): sweep đối soát chạy trên scheduler pool = 1 (H20) và GỌI MẠNG — timeout cứng, ngắn, bỏ lượt
         * nếu quá hạn. Bỏ một lượt đối soát không mất gì vì D8 là "chỉ log".
         */
        private int reconciliationTimeoutSeconds = 5;
    }
}
