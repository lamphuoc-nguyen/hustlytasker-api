package xyz.hustlytasker.billing.gateway;

import lombok.extern.slf4j.Slf4j;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Xác minh chữ ký webhook theo định dạng <b>Paddle Billing</b> — header {@code Paddle-Signature} dạng
 * {@code ts=<unix seconds>;h1=<hex HMAC-SHA256>}, payload ký = {@code "<ts>:<raw body>"} (dấu hai chấm).
 * Cùng khuôn {@code MuxSignatureVerifier} của F06 (Mux dùng {@code t=…,v1=…} và {@code "<t>.<body>"}) — chỉ
 * khác dấu phân cách, nên copy có chủ ý thay vì tổng quát hoá: hai định dạng là hai hợp đồng với hai bên
 * thứ ba, mỗi cái đổi độc lập.
 *
 * <p>⚠️ <b>Verify lại định dạng này với tài liệu Paddle hiện hành ở C2</b> (developer.paddle.com → "Verify
 * webhook signatures") trước khi bật {@code BILLING_MOCK=false}. Ghi ở đây theo tài liệu công khai
 * 2026-09-09, chưa có tài khoản để chạy thật.
 *
 * <p>Không phải bean — {@link FakePaymentGateway} và {@code PaddlePaymentGateway} mỗi bên tạo một instance với
 * secret của mình; {@code Clock} tiêm được để test cửa sổ thời gian không cần đợi.
 */
@Slf4j
public final class WebhookSignatureVerifier {

    public static final String HEADER = "Paddle-Signature";
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final String secret;
    private final int toleranceSeconds;
    private final Clock clock;

    public WebhookSignatureVerifier(String secret, int toleranceSeconds, Clock clock) {
        this.secret = secret;
        this.toleranceSeconds = toleranceSeconds;
        this.clock = clock;
    }

    /** {@code false} = từ chối. Thiếu secret ⇒ từ chối TẤT CẢ và log ERROR — cấu hình thiếu không phải cửa mở. */
    public boolean isValid(String rawBody, String signatureHeader) {
        if (secret == null || secret.isBlank()) {
            log.error("F17: secret webhook trống — từ chối mọi webhook cho tới khi được cấu hình.");
            return false;
        }
        if (rawBody == null || signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }
        String timestamp = null;
        String provided = null;
        for (String segment : signatureHeader.split(";")) {
            String trimmed = segment.trim();
            if (trimmed.startsWith("ts=")) {
                timestamp = trimmed.substring(3);
            } else if (trimmed.startsWith("h1=")) {
                provided = trimmed.substring(3);
            }
        }
        if (timestamp == null || provided == null) {
            return false;
        }
        long timestampSeconds;
        try {
            timestampSeconds = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            return false;
        }
        long skew = Math.abs(Instant.now(clock).getEpochSecond() - timestampSeconds);
        if (skew > toleranceSeconds) {
            log.warn("F17: webhook bị từ chối vì lệch {}s so với cửa sổ {}s (chống replay)", skew, toleranceSeconds);
            return false;
        }
        String expected = hmacHex(secret, timestamp + ":" + rawBody);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    /** Ký một body — cho {@link FakePaymentGateway} và test dựng header hợp lệ/không hợp lệ. */
    public String sign(String rawBody, long timestampSeconds) {
        return "ts=" + timestampSeconds + ";h1=" + hmacHex(secret, timestampSeconds + ":" + rawBody);
    }

    private static String hmacHex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("F17: không tính được HMAC cho webhook", e);
        }
    }
}
