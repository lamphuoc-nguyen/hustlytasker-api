package xyz.hustlytasker.billing.gateway;

import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;

/**
 * Đầu vào {@link PaymentGateway#createCheckout}. {@code subscriptionId} là id nội bộ của {@code PlanSubscription}
 * (đang {@code PENDING}) — adapter gửi nó làm {@code custom_data}/passthrough để webhook về khớp được đúng
 * thuê bao mà không phải tin vào email. {@code customerEmail} chỉ để cổng điền sẵn form, không phải khoá.
 */
public record CheckoutSpec(
        String subscriptionId,
        String ownerProfileId,
        PlanCode planCode,
        BillingInterval interval,
        int extraSeats,
        String customerEmail,
        String successUrl,
        String cancelUrl
) {
}
