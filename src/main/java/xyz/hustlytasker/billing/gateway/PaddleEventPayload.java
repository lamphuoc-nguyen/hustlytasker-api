package xyz.hustlytasker.billing.gateway;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Các trường của body webhook Paddle mà máy trạng thái §4 đọc — MỘT chỗ duy nhất biết hình dạng JSON của cổng.
 * {@link FakePaymentGateway} dùng cùng hình dạng, nên test dựng body theo đúng khuôn này.
 *
 * <p>⚠️ <b>Giả định theo tài liệu công khai 2026-09-09, verify ở C2 khi có sandbox:</b>
 * <pre>
 * { "event_id": "evt_…", "event_type": "subscription.activated", "occurred_at": "2026-…Z",
 *   "data": { "id": "sub_…", "status": "active", "customer_id": "ctm_…",
 *             "current_billing_period": { "starts_at": "…", "ends_at": "…" },
 *             "canceled_at": null, "scheduled_change": { "action": "cancel", "effective_at": "…" } | null,
 *             "custom_data": { "subscriptionId": "<PlanSubscription.id>", "planCode": "AGENCY" } } }
 * transaction.*: data.id = "txn_…", data.subscription_id, data.customer_id, data.currency_code,
 *                data.details.totals.total (chuỗi, đơn vị nhỏ nhất), data.billing_period.{starts_at,ends_at}
 * </pre>
 * {@code custom_data.subscriptionId} là khoá khớp ưu tiên — ta đặt nó lúc tạo checkout, nên không phải tin email.
 *
 * <p>D7: số tiền Paddle là chuỗi đơn vị nhỏ nhất; quy đổi sang {@code BigDecimal} thật ở {@link #amount()} theo
 * đồng tiền — VND/JPY/KRW hệ số 1, còn lại 100. Bẫy {@code ×100} nằm đúng ở đây và chỉ ở đây.
 */
public record PaddleEventPayload(
        String eventType,
        String dataId,
        String status,
        String customerId,
        String subscriptionId,
        String ourSubscriptionId,
        String planCode,
        LocalDateTime periodStart,
        LocalDateTime periodEnd,
        LocalDateTime canceledAt,
        boolean cancelScheduled,
        String currencyCode,
        String totalMinorUnits,
        /**
         * {@code items[].price.id} → {@code quantity} của chính sự kiện này.
         *
         * <p><b>Vì sao phải có (đo trên sandbox thật 2026-09-10):</b> {@code custom_data} được ghi MỘT LẦN lúc
         * tạo checkout và Paddle <b>không bao giờ cập nhật nó</b> khi đổi gói — {@code changePlan} chỉ PATCH
         * {@code items}. Nên mọi {@code subscription.updated} sau một lượt nâng gói vẫn mang
         * {@code custom_data.planCode} của gói CŨ, trong khi {@code items} đã là gói mới. Tin custom_data ⇒
         * lượt nâng gói bị chính webhook của nó ghi đè ngược lại sau vài giây: khách trả tiền gói cao, DB ghi
         * gói thấp, quota chặn theo gói thấp. Id giá là thứ DUY NHẤT nói đúng gói tại thời điểm sự kiện.
         */
        Map<String, Integer> itemQuantities
) {
    private static final Set<String> ZERO_DECIMAL = Set.of("VND", "JPY", "KRW", "CLP", "ISK", "UGX", "XAF", "XOF");

    public static PaddleEventPayload parse(ObjectMapper objectMapper, String rawBody) {
        JsonNode root = objectMapper.readTree(rawBody);
        JsonNode data = root.path("data");
        JsonNode custom = data.path("custom_data");
        JsonNode period = data.has("current_billing_period") ? data.path("current_billing_period") : data.path("billing_period");
        JsonNode scheduled = data.path("scheduled_change");
        return new PaddleEventPayload(
                text(root, "event_type"),
                text(data, "id"),
                text(data, "status"),
                text(data, "customer_id"),
                text(data, "subscription_id"),
                text(custom, "subscriptionId"),
                text(custom, "planCode"),
                time(period, "starts_at"),
                time(period, "ends_at"),
                time(data, "canceled_at"),
                !scheduled.isMissingNode() && !scheduled.isNull() && "cancel".equals(text(scheduled, "action")),
                text(data, "currency_code"),
                text(data.path("details").path("totals"), "total"),
                items(data));
    }

    private static Map<String, Integer> items(JsonNode data) {
        JsonNode items = data.path("items");
        if (!items.isArray()) {
            return Map.of();
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        for (JsonNode item : items) {
            String priceId = text(item.path("price"), "id");
            if (priceId != null) {
                // transaction.* để quantity ở gốc item; subscription.* cũng vậy. Thiếu ⇒ coi như 1.
                JsonNode qty = item.get("quantity");
                out.put(priceId, qty == null || qty.isNull() ? 1 : qty.asInt(1));
            }
        }
        return out;
    }

    public boolean isSubscriptionEvent() {
        return eventType != null && eventType.startsWith("subscription.");
    }

    public boolean isTransactionEvent() {
        return eventType != null && eventType.startsWith("transaction.");
    }

    /** Id subscription bên Paddle bất kể loại sự kiện. */
    public String gatewaySubscriptionId() {
        return isSubscriptionEvent() ? dataId : subscriptionId;
    }

    public BigDecimal amount() {
        return toMajorUnits(totalMinorUnits, currencyCode);
    }

    /**
     * Chuỗi đơn vị nhỏ nhất của Paddle → số tiền thật. {@code "3500"} + {@code "USD"} = {@code 35.00};
     * {@code "990000"} + {@code "VND"} = {@code 990000} (VND không có phần thập phân).
     *
     * <p>Tách ra {@code static} để {@link PaddlePaymentGateway#fetchPrice} dùng chung — giá đọc từ
     * {@code GET /prices} cũng là minor units, và một bản sao thứ hai của danh sách zero-decimal là một
     * bản sao sẽ lệch.
     */
    static BigDecimal toMajorUnits(String minorUnits, String currencyCode) {
        if (minorUnits == null || minorUnits.isBlank()) {
            return BigDecimal.ZERO;
        }
        BigDecimal minor = new BigDecimal(minorUnits);
        String cur = currencyCode == null ? "" : currencyCode.toUpperCase();
        return ZERO_DECIMAL.contains(cur) ? minor : minor.movePointLeft(2);
    }

    private static String text(JsonNode node, String field) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    private static LocalDateTime time(JsonNode node, String field) {
        String s = text(node, field);
        return s == null ? null : OffsetDateTime.parse(s).atZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
