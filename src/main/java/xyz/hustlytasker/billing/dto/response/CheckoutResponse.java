package xyz.hustlytasker.billing.dto.response;

/** §3.2: FE redirect tới {@code checkoutUrl}; {@code subscriptionId} đang {@code PENDING} cho tới khi webhook về. */
public record CheckoutResponse(String subscriptionId, String checkoutUrl) {
}
