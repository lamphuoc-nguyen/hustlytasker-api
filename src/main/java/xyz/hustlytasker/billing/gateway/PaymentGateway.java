package xyz.hustlytasker.billing.gateway;

import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;

import java.util.Optional;

/**
 * F17 C1 — PORT cổng thanh toán, thiết kế <b>trung lập với cổng</b> (D1 khung gốc, giữ nguyên sau khi đổi
 * Stripe → Paddle ở A2): đủ chỗ cho cả cổng có recurring (Paddle — chỉ cần "tạo subscription", cổng tự trừ
 * tiền mỗi kỳ) lẫn cổng không có (SePay VietQR, C3 hoãn — "tạo link thu tiền cho kỳ N", ta tự chuyển
 * {@code ACTIVE → GRACE → EXPIRED}). Nếu port chỉ vừa một hình dạng thì C3 sẽ phải viết lại port, không phải
 * thêm adapter — đó là toàn bộ lý do của các {@code Optional} bên dưới.
 *
 * <p>Ba bất biến mọi adapter phải giữ:
 * <ol>
 *   <li><b>Chữ ký sai ⇒ từ chối</b>, không log-rồi-cho-qua. Thiếu secret ⇒ từ chối TẤT CẢ (khuôn
 *       {@code MuxSignatureVerifier}: cấu hình thiếu không được biến webhook thành cửa mở).</li>
 *   <li><b>Không dữ liệu thẻ đi qua đây</b> (D11). Adapter chỉ trao đổi id/URL do cổng cấp.</li>
 *   <li><b>Tiền là {@code BigDecimal} + {@code currency}</b> ở mọi tham số/kết quả (D7); quy đổi sang đơn vị
 *       nhỏ nhất của cổng nằm TRONG adapter, không rò ra service hay entity.</li>
 * </ol>
 *
 * <p>Adapter được chọn bằng {@code app.billing.mock}: {@code true} ⇒ {@link FakePaymentGateway};
 * {@code false} ⇒ {@code PaddlePaymentGateway} (C2, chờ tài khoản Paddle được duyệt).
 */
public interface PaymentGateway {

    /** Giá trị ghi vào {@code WebhookEvent.provider} / {@code GatewayTransaction.provider}. */
    String providerName();

    /**
     * §3.2: tạo phiên checkout ở cổng và trả URL để redirect. <b>Redirect quay về KHÔNG được tin</b> (§3.4) —
     * thuê bao chỉ đổi trạng thái khi webhook về; cho tới lúc đó nó là {@code PENDING}.
     */
    CheckoutSession createCheckout(CheckoutSpec spec);

    /** Xác minh chữ ký + cửa sổ thời gian của một webhook. {@code false} = từ chối 401, không ghi sổ. */
    boolean isWebhookSignatureValid(String rawBody, String signatureHeader);

    /**
     * Rút {@code (id, type, occurredAt)} từ body đã xác minh. Ném {@code AppException(BAD_REQUEST)} nếu thiếu
     * id/type — một webhook không có id không thể ghi sổ idempotent được.
     */
    GatewayEvent parseEvent(String rawBody);

    /** D9: huỷ — mặc định hiệu lực CUỐI KỲ (khách dùng nốt kỳ đã trả), {@code atPeriodEnd=false} chỉ cho ADMIN. */
    void cancelSubscription(String gatewaySubscriptionId, boolean atPeriodEnd);

    /**
     * E2E_BILLING_FIX C5 (bảng §0.1) — "Tiếp tục gói": gỡ lịch huỷ cuối kỳ của một thuê bao còn sống bên cổng. KHÔNG thu
     * tiền, không đổi ngày gia hạn. Thuê bao đã huỷ hẳn bên cổng (terminal) không đi đường này — service chặn trước (1635).
     */
    void resumeSubscription(String gatewaySubscriptionId);

    /**
     * D9: đổi gói / đổi chu kỳ / đổi số ghế. Lên gói ⇒ {@code prorateImmediately=true} (tính ngay + quyền mới
     * ngay); xuống gói ⇒ {@code false} (áp cuối kỳ, không hoàn tiền). Adapter KHÔNG được để cổng áp mặc định
     * của nó — truyền tường minh.
     *
     * <p>N73 (C7): nếu bên cổng đang giữ LỊCH HUỶ, adapter gỡ nó trong CÙNG lượt đổi gói (đổi gói = khách muốn tiếp tục,
     * chuẩn Stripe/Recurly) và tính proration như thuê bao không có lịch huỷ. Lịch thay đổi khác (tạm dừng) giữ nguyên.
     */
    void changePlan(String gatewaySubscriptionId, PlanCode planCode, BillingInterval interval,
                    int extraSeats, boolean prorateImmediately);

    /**
     * D8: ảnh chụp trạng thái bên cổng để sweep đối soát so với DB (chỉ ghi WARN). Adapter PHẢI áp timeout
     * cứng {@code app.billing.paddle.reconciliation-timeout-seconds} (D10 (1)) — chạy trên scheduler pool = 1.
     * {@code Optional.empty()} = cổng không biết id này (hoặc cổng không có khái niệm subscription — C3).
     */
    Optional<GatewaySubscriptionSnapshot> fetchSubscription(String gatewaySubscriptionId);

    /**
     * Đọc một dòng giá trong catalog của cổng. {@code empty} = cổng không có id đó (admin gõ sai / price đã
     * bị xoá) — người gọi phải coi đó là lỗi cấu hình, KHÔNG phải lỗi hệ thống.
     *
     * <p>Đây là đường DUY NHẤT số tiền đi vào bảng {@code Plan}: admin cấu hình price id, hệ thống đọc số
     * tiền về (chốt 2026-09-10). Không có method nào cho phép ghi số tiền theo chiều ngược lại.
     */
    Optional<GatewayPrice> fetchPrice(String priceId);

    /** URL customer portal (đổi thẻ, xem hoá đơn, tự huỷ) — Paddle có; cổng không có trả {@code empty}. */
    Optional<String> customerPortalUrl(String gatewayCustomerId);
}
