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

    /**
     * Without {@code sid}: the shape every token had before QA VQ-08. The JWT filter accepts such a token only within one
     * access-token lifetime from its {@code iat}. Every production issuer now uses the overload below; this one stays for
     * test fixtures and for reading old tokens.
     */
    public String generateAccessToken(String userId, String role, Integer sessionVersion, String activeProfileId, String impersonatorId) {
        return generateAccessToken(userId, role, sessionVersion, activeProfileId, impersonatorId, null, null);
    }

    /**
     * QA VQ-08/VQ-09 — {@code sessionId} is the sign-in ({@code Session.familyId}) the token belongs to, written as the claim
     * {@value #SESSION_ID_CLAIM}: the JWT filter refuses the token as soon as that sign-in is logged out, revoked or expired.
     * {@code notAfter} (nullable) caps the expiry, so a token never outlives the session that issued it.
     */
    public String generateAccessToken(String userId, String role, Integer sessionVersion, String activeProfileId,
                                      String impersonatorId, String sessionId, java.time.Instant notAfter) {
        Date now = new Date();
        long expiryMs = now.getTime() + accessTokenExpirationMs;
        if (notAfter != null) {
            expiryMs = Math.min(expiryMs, notAfter.toEpochMilli());
        }
        Date expiryDate = new Date(expiryMs);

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
        if (sessionId != null) {
            builder.claim(SESSION_ID_CLAIM, sessionId);
        }

        return builder.signWith(secretKey).compact();
    }

    /** QA VQ-08 — the claim naming the sign-in ({@code Session.familyId}) an access token belongs to. */
    public static final String SESSION_ID_CLAIM = "sid";

    /** The sign-in this token belongs to; {@code null} for a token minted before QA VQ-08. */
    public String extractSessionId(String token) {
        return extractClaims(token).get(SESSION_ID_CLAIM, String.class);
    }

    public Date extractIssuedAt(String token) {
        return extractClaims(token).getIssuedAt();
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
