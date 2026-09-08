package xyz.hustlytasker.integration.service;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 Giai đoạn A — {@code TokenEncryptionService}.
 *
 * <p>Bản cũ dùng {@code Cipher.getInstance("AES")} (= <b>AES/ECB</b>, không IV, không tag) và có
 * <b>khoá mặc định nằm trong source</b>. Bốn mệnh đề dưới đây là bốn thứ ECB + khoá mặc định KHÔNG
 * thoả — nên nếu ai đó lỡ đổi ngược lại, ít nhất một test ở đây sẽ đỏ.
 */
class TokenEncryptionServiceTest {

    private static final String KEY_32 = "unit-test-only-aes256-key-32byte";

    private TokenEncryptionService service() {
        return new TokenEncryptionService(KEY_32);
    }

    @Test
    void encryptThenDecrypt_roundTripsTheOriginalToken() {
        TokenEncryptionService s = service();
        String token = "ya29.a0AfB_by-secret-oauth-token";

        assertEquals(token, s.decryptToken(s.encryptToken(token)));
    }

    /**
     * ⚠️ Mệnh đề chính chống ECB. ECB là <b>xác định</b>: cùng plaintext luôn ra cùng ciphertext,
     * nên chỉ nhìn cột trong DB là biết hai hàng dùng chung token. GCM với IV ngẫu nhiên thì không.
     */
    @Test
    void encryptingTheSameTokenTwice_producesDifferentCiphertexts() {
        TokenEncryptionService s = service();
        String token = "cùng-một-token";

        String first = s.encryptToken(token);
        String second = s.encryptToken(token);

        assertNotEquals(first, second, "IV ngẫu nhiên ⇒ hai lượt mã hoá KHÔNG được giống nhau (ECB thì giống)");
        assertEquals(token, s.decryptToken(first));
        assertEquals(token, s.decryptToken(second));
    }

    /**
     * Mệnh đề thứ hai chống ECB: GCM có tag toàn vẹn. ECB không có, nên ciphertext bị sửa sẽ giải mã
     * ra rác <b>mà không có lỗi nào</b> — kẻ ghi được vào DB lật được từng block.
     */
    @Test
    void tamperedCiphertext_isRejectedInsteadOfDecryptingToGarbage() {
        TokenEncryptionService s = service();
        byte[] raw = Base64.getDecoder().decode(s.encryptToken("token-cần-bảo-vệ"));
        // Lật một bit ở giữa phần ciphertext (sau IV 12 byte).
        raw[raw.length - 5] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(raw);

        assertThrows(IllegalStateException.class, () -> s.decryptToken(tampered));
    }

    @Test
    void nullIn_nullOut_soCallersNeedNoSpecialCase() {
        TokenEncryptionService s = service();
        assertNull(s.encryptToken(null));
        assertNull(s.decryptToken(null));
    }

    /**
     * ⚠️ Ghim việc KHÔNG CÓ khoá mặc định. Bản cũ khai
     * {@code @Value("${app.security.encryption.key:12345678901234567890123456789012}")} — env var
     * không set (và nó chưa từng có trong yml lẫn env.example) ⇒ mọi OAuth token mã hoá bằng một
     * khoá nằm trong git, không dấu hiệu nào.
     */
    @Test
    void constructing_withoutAKey_failsFastInsteadOfUsingABuiltInDefault() {
        IllegalStateException blank = assertThrows(IllegalStateException.class,
                () -> new TokenEncryptionService(""));
        assertTrue(blank.getMessage().contains("TOKEN_ENCRYPTION_KEY"),
                "thông điệp phải nêu TÊN BIẾN còn trống: " + blank.getMessage());

        assertThrows(IllegalStateException.class, () -> new TokenEncryptionService(null));
    }

    /**
     * Khoá sai độ dài phải NỔ, không được tự đệm cho vừa: một khoá 20 ký tự bị đệm ngầm thành 24
     * byte là một khoá yếu hơn thứ người vận hành nghĩ họ đã đặt.
     */
    @Test
    void constructing_withAWrongLengthKey_isRejectedRatherThanSilentlyPadded() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new TokenEncryptionService("quá-ngắn"));
        assertTrue(e.getMessage().contains("16, 24"), e.getMessage());
    }

    @Test
    void aSixteenByteKey_isAcceptedAsValidAes128() {
        TokenEncryptionService s = new TokenEncryptionService("exactly16bytekey");
        assertEquals("abc", s.decryptToken(s.encryptToken("abc")));
    }
}
