package xyz.hustlytasker.review.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Opaque bearer token cho cả {@code GuestSession} (F08 A2) lẫn {@code ShareLinkUnlock} (A3/A8) — cùng
 * một cơ chế cho cả hai, đúng quyết định A3. Không dùng lại {@code JwtUtil} của module {@code auth}:
 * hai method cần ở đây (random token + sha256) không cần state của JwtUtil (JWT secret, TTL), và
 * {@code review}'s {@code package-info} chỉ khai {@code auth::service}, không khai {@code auth::util}
 * — thêm một dòng phụ thuộc module chỉ để dùng 2 method thuần tuý không đáng.
 *
 * <p>256-bit random, hex-encoded — cùng hình dạng {@code JwtUtil.generateRandomRefreshToken()} của F01.
 */
public final class GuestTokenGenerator {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private GuestTokenGenerator() {
    }

    public static String generate() {
        byte[] randomBytes = new byte[32];
        SECURE_RANDOM.nextBytes(randomBytes);
        return HexFormat.of().formatHex(randomBytes);
    }

    public static String hash(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not found", e);
        }
    }
}
