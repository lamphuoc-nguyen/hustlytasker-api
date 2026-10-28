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

    /**
     * {@code false} ⇒ {@code FakePaymentGateway} từ chối MỌI webhook, kể cả chữ ký đúng. Mặc định {@code true} để test
     * đi qua webhook thật; {@code application-prod.yml} đặt cứng {@code false} (2026-09-11) — secret của bản giả là
     * hằng số {@code FakePaymentGateway.WEBHOOK_SECRET} nằm trong repo, nên ở prod nhận webhook bằng nó tức là ai đọc
     * được mã nguồn cũng tự ký được sự kiện "đã thanh toán".
     */
    private boolean fakeWebhooksEnabled = true;

    /** ISO-8601 local date-time; rỗng = chưa cưỡng chế. Xem javadoc class. */
    private String enforcementStart = "";

    /** D6 / legacy {@code readOnlyGraceDays}: hết hiệu lực ⇒ chỉ-đọc ngần này ngày rồi mới {@code LOCKED}. */
    private int graceDays = 30;

    private Paddle paddle = new Paddle();

    private Webhook webhook = new Webhook();

    /**
     * Cửa sổ sweep (a) của {@code BillingJanitor}. Từng cùng số với {@code app.review.webhook} (F16 D8, 1h..7d); N72 (B4,
     * 2026-10-28) hạ cận trên xuống PHÚT: một {@code subscription.canceled}/{@code past_due} kẹt lại không được chờ thêm
     * cả giờ. Phát lại khi listener còn chạy là vô hại — dòng sổ khoá FOR UPDATE + CAS {@code markProcessed}, sổ tiền
     * chống trùng, {@code subscription.*} cũ hơn bị bỏ (B3).
     */
    @Getter
    @Setter
    public static class Webhook {
        /** Chưa xử lý mà mới đến dưới ngần này phút thì bỏ qua lượt này: listener có thể đang chạy dở. */
        private int reenqueueMinAgeMinutes = 5;
        /** Quá ngần này ngày ⇒ thôi phát lại, log WARN thư chết, GIỮ dòng (bằng chứng một sự kiện tiền nong mất). */
        private int reenqueueMaxAgeDays = 7;
        private int deadLetterLogLimit = 20;
    }

    @Getter
    @Setter
    public static class Paddle {

        /** Xác minh trên developer.paddle.com 2026-09-09 (C2): chỉ có version 1. Gửi tường minh. */
        public static final String API_VERSION = "1";
        private static final String LIVE_BASE_URL = "https://api.paddle.com";
        private static final String SANDBOX_BASE_URL = "https://sandbox-api.paddle.com";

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
        /**
         * C2: timeout cứng cho các lệnh gọi API nằm TRONG request của người dùng (checkout, huỷ, đổi gói,
         * portal). Dài hơn {@link #reconciliationTimeoutSeconds} vì ở đây bỏ lượt = người dùng không mua được,
         * còn bỏ một lượt đối soát thì không mất gì (D8 chỉ log).
         */
        private int apiTimeoutSeconds = 10;
        /**
         * C2: đè base URL (chỉ dùng cho test/ghi hình). Rỗng ⇒ suy ra từ {@link #environment} —
         * {@code sandbox} ⇒ {@code sandbox-api.paddle.com}, còn lại ⇒ {@code api.paddle.com}.
         */
        private String apiBaseUrl = "";
        /**
         * C2: trang FE nhúng Paddle.js. Paddle trả về CHÍNH url này kèm {@code ?_ptxn=txn_…} trong
         * {@code data.checkout.url} của transaction, và đó là link ta đưa cho người dùng. Rỗng ⇒ Paddle dùng
         * "default payment link" cấu hình trong dashboard. ⚠️ ĐO 2026-09-10: default payment link là
         * BẮT BUỘC ở cấp tài khoản — thiếu nó thì {@code POST /transactions} ăn 400
         * {@code transaction_default_checkout_url_not_set} bất kể biến này có giá trị hay không. Cũ ghi
         * {@code data.checkout.url} về {@code null} và {@link xyz.hustlytasker.billing.gateway.PaddlePaymentGateway}
         * ném {@code BILLING_GATEWAY_ERROR} — đó là lỗi cấu hình, không phải lỗi mạng.
         */
        private String checkoutUrl = "";

        public String resolvedApiBaseUrl() {
            if (apiBaseUrl != null && !apiBaseUrl.isBlank()) {
                return apiBaseUrl.trim();
            }
            return "live".equalsIgnoreCase(environment) ? LIVE_BASE_URL : SANDBOX_BASE_URL;
        }
    }
}
