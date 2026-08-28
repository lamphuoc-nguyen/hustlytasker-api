package xyz.hustlytasker.portal.util;

import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * F09 D3 — sinh mã PIN 6 số và token huỷ đăng ký cho {@code ClientShareLink.notifyEmail*}. Cùng hình
 * dạng {@code review.util.GuestTokenGenerator} nhưng viết riêng: {@code portal} không phụ thuộc
 * {@code review} (xem javadoc {@code PortalTokenHasher} về lý do không mở một phụ thuộc chỉ để dùng 2
 * hàm thuần tuý).
 */
public final class PortalOtpGenerator {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private PortalOtpGenerator() {
    }

    /** 6 chữ số, 100000-999999 — cùng khuôn PIN của F08 D2. */
    public static String generate6DigitPin() {
        return String.valueOf(100000 + SECURE_RANDOM.nextInt(900000));
    }

    /** 256-bit random, hex-encoded — dùng cho {@code notifyEmailUnsubToken}. */
    public static String generateUnsubToken() {
        byte[] randomBytes = new byte[32];
        SECURE_RANDOM.nextBytes(randomBytes);
        return HexFormat.of().formatHex(randomBytes);
    }
}
