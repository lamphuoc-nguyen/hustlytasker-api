package xyz.hustlytasker.auth.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JwtUtilTest {

    private JwtUtil jwtUtil;

    @BeforeEach
    void setUp() {
        String secret = "super-secret-key-for-authentication-saas-must-be-at-least-256-bits-long";
        jwtUtil = new JwtUtil(secret, 900000L, 604800000L);
    }

    @Test
    void shouldGenerateAndValidateAccessToken() {
        String userId = "user-123";
        String role = "USER";
        Integer sessionVersion = 1;

        String token = jwtUtil.generateAccessToken(userId, role, sessionVersion);

        assertNotNull(token);
        assertTrue(jwtUtil.validateAccessToken(token));
        assertEquals(userId, jwtUtil.extractUserId(token));
        assertEquals(role, jwtUtil.extractRole(token));
        assertEquals(sessionVersion, jwtUtil.extractSessionVersion(token));
    }

    @Test
    void shouldGenerateAndHashRandomRefreshToken() {
        String rawToken1 = jwtUtil.generateRandomRefreshToken();
        String rawToken2 = jwtUtil.generateRandomRefreshToken();

        assertNotNull(rawToken1);
        assertNotNull(rawToken2);
        assertNotEquals(rawToken1, rawToken2);

        String hash1 = jwtUtil.hashToken(rawToken1);
        String hash2 = jwtUtil.hashToken(rawToken1);

        assertEquals(hash1, hash2);
        assertNotEquals(rawToken1, hash1);
    }

    // F01-5: JWT_SECRET ngắn phải fail-fast lúc boot, không được đệm zero-byte rồi log.warn
    // im lặng — trước đây "short" (5 ký tự) cho ra key thật 5 byte entropy + 27 byte 0x00 mà
    // app vẫn khởi động bình thường.
    @Test
    void shouldFailFastWhenSecretIsShorterThan32Bytes() {
        assertThrows(IllegalStateException.class, () -> new JwtUtil("short", 900000L, 604800000L));
    }

    @Test
    void shouldAcceptSecretOfExactly32Bytes() {
        String exactly32Bytes = "a".repeat(32);
        assertDoesNotThrow(() -> new JwtUtil(exactly32Bytes, 900000L, 604800000L));
    }
}
