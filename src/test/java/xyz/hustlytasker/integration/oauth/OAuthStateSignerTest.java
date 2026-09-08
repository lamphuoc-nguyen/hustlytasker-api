package xyz.hustlytasker.integration.oauth;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 lượt 2 — {@code state} là kênh DUY NHẤT mang {@code workspaceId} qua một {@code redirect_uri}
 * TĨNH (xem javadoc {@link OAuthStateSigner}). Ba mệnh đề bắt buộc: ký/verify khớp, chữ ký sai bị
 * từ chối, và hết hạn bị từ chối — thiếu một trong ba là state không còn chống được giả mạo.
 */
class OAuthStateSignerTest {

    // HMAC-SHA256 chấp nhận khoá độ dài bất kỳ (khác AES của TokenEncryptionService, vốn đòi đúng
    // 16/24/32 byte) — giá trị dưới đây chỉ cần khác rỗng.
    private static final String TEST_KEY = "unit-test-only-hmac-signing-key";

    private OAuthStateSigner signerAt(Instant now) {
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        return new OAuthStateSigner(TEST_KEY, clock);
    }

    @Test
    void sign_thenVerify_roundTripsTheSameWorkspaceAndUser() {
        OAuthStateSigner signer = signerAt(Instant.parse("2026-09-08T10:00:00Z"));

        String state = signer.sign("ws-1", "user-1");
        Optional<OAuthStateSigner.Claims> claims = signer.verify(state);

        assertTrue(claims.isPresent());
        assertEquals("ws-1", claims.get().workspaceId());
        assertEquals("user-1", claims.get().userId());
    }

    @Test
    void verify_withATamperedWorkspaceId_isRejected() {
        OAuthStateSigner signer = signerAt(Instant.parse("2026-09-08T10:00:00Z"));
        String state = signer.sign("ws-victim", "user-1");

        // Giải mã base64url, đổi workspaceId, mã hoá lại — mô phỏng kẻ tấn công sửa state để chiếm
        // quyền nối tích hợp vào MỘT WORKSPACE KHÁC bằng chính phiên hợp lệ của mình.
        String decoded = new String(java.util.Base64.getUrlDecoder().decode(state), java.nio.charset.StandardCharsets.UTF_8);
        String tampered = decoded.replaceFirst("ws-victim", "ws-attacker");
        String tamperedState = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(tampered.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        assertTrue(signer.verify(tamperedState).isEmpty());
    }

    @Test
    void verify_afterTheTenMinuteTtlExpires_isRejected() {
        Instant issuedAt = Instant.parse("2026-09-08T10:00:00Z");
        String state = signerAt(issuedAt).sign("ws-1", "user-1");

        // Cùng state, verify bằng một signer "đồng hồ" đứng sau 10 phút 1 giây.
        OAuthStateSigner laterSigner = signerAt(issuedAt.plusSeconds(601));

        assertTrue(laterSigner.verify(state).isEmpty());
    }

    @Test
    void verify_justBeforeTheTtlExpires_isStillAccepted() {
        Instant issuedAt = Instant.parse("2026-09-08T10:00:00Z");
        String state = signerAt(issuedAt).sign("ws-1", "user-1");

        OAuthStateSigner laterSigner = signerAt(issuedAt.plusSeconds(599));

        assertTrue(laterSigner.verify(state).isPresent());
    }

    @Test
    void verify_aRandomGarbageString_isRejectedWithoutThrowing() {
        OAuthStateSigner signer = signerAt(Instant.parse("2026-09-08T10:00:00Z"));

        assertTrue(signer.verify("not-a-real-state-at-all").isEmpty());
        assertTrue(signer.verify("").isEmpty());
    }

    @Test
    void verify_aStateSignedByADifferentKey_isRejected() {
        Instant now = Instant.parse("2026-09-08T10:00:00Z");
        OAuthStateSigner signerA = new OAuthStateSigner(TEST_KEY, Clock.fixed(now, ZoneOffset.UTC));
        OAuthStateSigner signerB = new OAuthStateSigner("a-completely-different-signing-key", Clock.fixed(now, ZoneOffset.UTC));

        String state = signerA.sign("ws-1", "user-1");

        assertTrue(signerB.verify(state).isEmpty());
    }
}
