package xyz.hustlytasker.review.media;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.config.ReviewProperties;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Xác minh header {@code Mux-Signature} của webhook (sequence #39, alt #8).
 *
 * <p>Định dạng header: {@code t=<unix seconds>,v1=<hex hmac-sha256>}, trong đó chữ ký được tính trên
 * chuỗi {@code "<t>.<raw body>"} bằng {@code MUX_WEBHOOK_SECRET}.
 *
 * <p><b>Hai chi tiết bắt buộc, sai một cái là hỏng cả cơ chế:</b>
 * <ol>
 *   <li><b>Phải ký trên RAW BODY, đúng từng byte.</b> Controller nhận {@code @RequestBody String},
 *       không phải DTO — parse JSON rồi serialize lại sẽ đổi thứ tự khoá/khoảng trắng và chữ ký luôn
 *       sai, một cách rất khó nhìn ra.</li>
 *   <li><b>Phải so sánh constant-time</b> ({@link MessageDigest#isEqual}). So sánh bằng
 *       {@code String.equals} rò rỉ độ dài tiền tố khớp qua thời gian chạy, biến chữ ký thành thứ có
 *       thể dò từng byte.</li>
 * </ol>
 *
 * <p>Cửa sổ thời gian ({@code app.review.mux.webhook-tolerance-seconds}, mặc định 300s) là để chống
 * replay: một request đã bị bắt lại không dùng lại được sau khi hết hạn, dù chữ ký vẫn đúng. Dùng
 * {@link Clock} tiêm được (F05 A9) nên test lệch giờ không cần {@code Thread.sleep}.
 */
@Slf4j
@Component
public class MuxSignatureVerifier {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final ReviewProperties properties;
    private final Clock clock;

    public MuxSignatureVerifier(ReviewProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * @return true nếu header hợp lệ VÀ còn trong cửa sổ thời gian. Mọi trường hợp còn lại trả false
     * (không ném) — caller dịch thẳng thành 401, đúng như Mux mong đợi để nó retry.
     */
    public boolean isValid(String rawBody, String signatureHeader) {
        String secret = properties.getMux().getWebhookSecret();
        if (secret == null || secret.isBlank()) {
            // Không có secret thì KHÔNG thể xác minh gì cả. Trả false (từ chối tất cả) thay vì true
            // (nhận tất cả) — cấu hình thiếu không được phép biến webhook thành cửa mở.
            log.error("F06: MUX_WEBHOOK_SECRET trống — từ chối mọi webhook cho tới khi được cấu hình.");
            return false;
        }
        if (rawBody == null || signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }

        String timestamp = null;
        String providedSignature = null;
        for (String segment : signatureHeader.split(",")) {
            String trimmed = segment.trim();
            if (trimmed.startsWith("t=")) {
                timestamp = trimmed.substring(2);
            } else if (trimmed.startsWith("v1=")) {
                providedSignature = trimmed.substring(3);
            }
        }
        if (timestamp == null || providedSignature == null) {
            return false;
        }

        long timestampSeconds;
        try {
            timestampSeconds = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            return false;
        }
        long skewSeconds = Math.abs(Instant.now(clock).getEpochSecond() - timestampSeconds);
        if (skewSeconds > properties.getMux().getWebhookToleranceSeconds()) {
            log.warn("F06: webhook Mux bị từ chối vì lệch {}s so với cửa sổ cho phép", skewSeconds);
            return false;
        }

        String expected = hmacHex(secret, timestamp + "." + rawBody);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                providedSignature.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Dựng header {@code Mux-Signature} cho một body. Dùng trong test để gửi webhook "thật" qua đúng
     * endpoint thật thay vì mock lớp verifier đi — mock nó thì chính cơ chế bảo vệ không còn được test.
     */
    public String sign(String rawBody, long timestampSeconds) {
        String secret = properties.getMux().getWebhookSecret();
        return "t=" + timestampSeconds + ",v1=" + hmacHex(secret, timestampSeconds + "." + rawBody);
    }

    private static String hmacHex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("F06: không tính được HMAC cho webhook Mux", e);
        }
    }
}
