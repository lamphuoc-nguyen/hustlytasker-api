package xyz.hustlytasker.auth.entity;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OC D6 (OPEN_ITEMS N11): ba entity auth từng tự đọc {@code LocalDateTime.now()} trong {@code isExpired()} — không tiêm được đồng
 * hồ nên biên hết hạn không test được. Nay caller đưa {@code now} (từ bean {@code Clock}) vào; test ghim đúng biên ±1 giây và
 * ngữ nghĩa "hết hạn = {@code expiresAt} TRƯỚC now" (đúng mốc thì chưa hết hạn).
 */
class ExpiryClockBoundaryTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2030, 1, 1, 0, 0, 0);

    @Test
    void session_expiresAtOneSecondBeforeNow_isExpired_oneSecondAfter_isValid() {
        assertTrue(Session.builder().expiresAt(NOW.minusSeconds(1)).build().isExpired(NOW));
        assertFalse(Session.builder().expiresAt(NOW.plusSeconds(1)).build().isExpired(NOW));
        assertFalse(Session.builder().expiresAt(NOW).build().isExpired(NOW), "đúng mốc: chưa hết hạn");
        assertTrue(Session.builder().expiresAt(NOW.plusSeconds(1)).build().isValid(NOW));
        assertFalse(Session.builder().expiresAt(NOW.plusSeconds(1)).revokedAt(NOW.minusDays(1)).build().isValid(NOW));
        assertFalse(Session.builder().expiresAt(null).build().isExpired(NOW), "không có hạn = không hết hạn (hợp đồng cũ giữ nguyên)");
    }

    @Test
    void passwordResetOtp_boundary() {
        assertTrue(PasswordResetOTP.builder().expiresAt(NOW.minusSeconds(1)).build().isExpired(NOW));
        assertFalse(PasswordResetOTP.builder().expiresAt(NOW.plusSeconds(1)).build().isExpired(NOW));
        assertTrue(PasswordResetOTP.builder().expiresAt(NOW.plusSeconds(1)).attemptCount(0).build().isValid(NOW));
        assertFalse(PasswordResetOTP.builder().expiresAt(NOW.minusSeconds(1)).attemptCount(0).build().isValid(NOW));
    }

    @Test
    void emailVerificationToken_boundary() {
        assertTrue(EmailVerificationToken.builder().expiresAt(NOW.minusSeconds(1)).build().isExpired(NOW));
        assertFalse(EmailVerificationToken.builder().expiresAt(NOW.plusSeconds(1)).build().isExpired(NOW));
        assertTrue(EmailVerificationToken.builder().expiresAt(NOW.plusSeconds(1)).build().isValid(NOW));
        assertFalse(EmailVerificationToken.builder().expiresAt(NOW.plusSeconds(1)).usedAt(NOW.minusMinutes(1)).build().isValid(NOW));
    }
}
