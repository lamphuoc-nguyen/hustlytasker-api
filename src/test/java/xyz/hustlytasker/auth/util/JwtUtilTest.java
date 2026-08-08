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
}
