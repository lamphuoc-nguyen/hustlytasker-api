package xyz.hustlytasker.auth.util;

import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Date;
import java.util.HexFormat;

@Slf4j
@Component
public class JwtUtil {

    private final SecretKey secretKey;
    private final long accessTokenExpirationMs;
    private final long refreshTokenExpirationMs;
    private final SecureRandom secureRandom = new SecureRandom();

    public JwtUtil(
            @Value("${app.jwt.secret}") String secret,
            @Value("${app.jwt.access-token-expiration-ms:900000}") long accessTokenExpirationMs,
            @Value("${app.jwt.refresh-token-expiration-ms:604800000}") long refreshTokenExpirationMs
    ) {
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < 32) {
            // Trước đây đệm zero-byte cho đủ 32 byte rồi chỉ log.warn — thoả mãn yêu cầu độ
            // dài của thư viện JJWT, KHÔNG thoả mãn yêu cầu entropy: JWT_SECRET=short (5 ký
            // tự) cho ra key thật là 5 byte entropy + 27 byte 0x00, và app boot bình thường.
            // Fail-fast ở đây thay vì log.warn: boot fail lúc deploy tốt hơn nhiều so với
            // phát hiện ra key yếu sau khi đã lộ.
            throw new IllegalStateException(
                    "app.jwt.secret (JWT_SECRET) phải có ít nhất 32 byte (256 bit) sau khi encode UTF-8, "
                            + "hiện chỉ có " + keyBytes.length + " byte. Sinh key mới bằng, ví dụ: "
                            + "openssl rand -base64 32");
        }
        this.secretKey = Keys.hmacShaKeyFor(keyBytes);
        this.accessTokenExpirationMs = accessTokenExpirationMs;
        this.refreshTokenExpirationMs = refreshTokenExpirationMs;
    }

    public String generateAccessToken(String userId, String role, Integer sessionVersion) {
        return generateAccessToken(userId, role, sessionVersion, null);
    }

    // activeProfileId là claim tuỳ chọn (F02) — null nếu user chưa chọn Profile.
    public String generateAccessToken(String userId, String role, Integer sessionVersion, String activeProfileId) {
        return generateAccessToken(userId, role, sessionVersion, activeProfileId, null);
    }

    public String generateAccessToken(String userId, String role, Integer sessionVersion, String activeProfileId, String impersonatorId) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + accessTokenExpirationMs);

        JwtBuilder builder = Jwts.builder()
                .subject(userId)
                .claim("role", role)
                .claim("sessionVersion", sessionVersion)
                .issuedAt(now)
                .expiration(expiryDate);

        if (activeProfileId != null) {
            builder.claim("activeProfileId", activeProfileId);
        }
        if (impersonatorId != null) {
            builder.claim("impersonatorId", impersonatorId);
        }

        return builder.signWith(secretKey).compact();
    }

    public Claims extractClaims(String token) {
        return Jwts.parser()
                .verifyWith(secretKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public String extractUserId(String token) {
        return extractClaims(token).getSubject();
    }

    public Integer extractSessionVersion(String token) {
        Claims claims = extractClaims(token);
        Object versionObj = claims.get("sessionVersion");
        if (versionObj instanceof Number number) {
            return number.intValue();
        }
        return null;
    }

    public String extractRole(String token) {
        return extractClaims(token).get("role", String.class);
    }

    public String extractActiveProfileId(String token) {
        return extractClaims(token).get("activeProfileId", String.class);
    }

    public String extractImpersonatorId(String token) {
        return extractClaims(token).get("impersonatorId", String.class);
    }

    public boolean validateAccessToken(String token) {
        try {
            Claims claims = extractClaims(token);
            return !claims.getExpiration().before(new Date());
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("Invalid JWT token: {}", e.getMessage());
            return false;
        }
    }

    public String generateRandomRefreshToken() {
        byte[] randomBytes = new byte[32];
        secureRandom.nextBytes(randomBytes);
        return HexFormat.of().formatHex(randomBytes);
    }

    public String hashToken(String token) {
        if (token == null) return null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not found", e);
        }
    }

    public long getAccessTokenExpirationMs() {
        return accessTokenExpirationMs;
    }

    public long getRefreshTokenExpirationMs() {
        return refreshTokenExpirationMs;
    }
}
