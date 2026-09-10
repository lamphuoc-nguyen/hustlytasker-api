package xyz.hustlytasker.billing.gateway;

/** Kết quả {@link PaymentGateway#createCheckout}: URL redirect + id phiên bên cổng (để đối chiếu khi webhook về). */
public record CheckoutSession(String checkoutUrl, String gatewaySessionId) {
}
