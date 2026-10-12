package xyz.hustlytasker.integration.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Mã hoá hai chiều `accessToken`/`refreshToken` của {@code IntegrationToken} trước khi xuống DB.
 *
 * <h2>Vì sao AES/GCM chứ không phải {@code Cipher.getInstance("AES")}</h2>
 * Lượt P2 đầu tiên gọi {@code Cipher.getInstance("AES")}, và <b>mặc định của JCE cho chuỗi đó là
 * {@code AES/ECB/PKCS5Padding}</b>. ECB có hai tính chất không chấp nhận được với dữ liệu này:
 * <ul>
 *   <li><b>Xác định (deterministic)</b> — cùng một plaintext luôn ra cùng một ciphertext, nên chỉ
 *       cần nhìn cột trong DB là biết hai hàng có dùng chung token hay không, và block 16 byte nào
 *       lặp lại giữa các hàng.</li>
 *   <li><b>Không xác thực (unauthenticated)</b> — không có tag toàn vẹn, nên ciphertext bị sửa sẽ
 *       giải mã ra rác mà không có lỗi nào; kẻ ghi được vào DB có thể lật từng block.</li>
 * </ul>
 * GCM đóng cả hai: IV ngẫu nhiên 12 byte cho mỗi lượt mã hoá (cùng plaintext ⇒ ciphertext khác
 * nhau) và tag 128-bit khiến mọi sửa đổi bị phát hiện lúc giải mã.
 *
 * <p><b>Định dạng lưu:</b> {@code base64(IV ‖ ciphertext ‖ tag)}. IV đi kèm ciphertext là chuẩn và
 * an toàn — IV không phải bí mật, nó chỉ phải <b>không lặp lại</b> với cùng một khoá.
 *
 * <h2>Vì sao KHÔNG có khoá mặc định</h2>
 * Bản cũ khai {@code @Value("${app.security.encryption.key:12345678901234567890123456789012}")} —
 * một khoá <b>nằm trong git</b>. Env var không set (và nó <b>chưa từng có mặt</b> trong
 * {@code application.yml} lẫn {@code env.example}) ⇒ toàn bộ OAuth token của người dùng được mã hoá
 * bằng một khoá ai đọc repo cũng biết, và <b>không có dấu hiệu nào cho thấy điều đó</b>.
 *
 * <p>Nay fail-fast lúc dựng bean, đúng khuôn {@code R2StorageImpl} của F06: thiếu credential thì
 * app chết ngay kèm tên biến còn trống, chứ không chạy tiếp rồi hỏng ở chỗ người dùng nhìn thấy.
 * Profile {@code local} có khoá dev-only trong {@code application-local.yml} (cùng khuôn
 * {@code app.jwt.secret}), nên test và máy dev không cần cấu hình gì.
 *
 * <p>W5-C (2026-10-04): exposed as the NamedInterface {@code integration::crypto} — this one type only — so {@code crm}
 * encrypts a client contact's Slack webhook and a personal invite token with the same key and cipher instead of a second
 * copy of this class. {@code integration} depends on nothing in {@code crm}, so the edge is one-way.
 */
@Service
@org.springframework.modulith.NamedInterface("crypto")
public class TokenEncryptionService {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH_BYTES = 12;
    private static final int TAG_LENGTH_BITS = 128;

    private final SecretKeySpec secretKey;
    private final SecureRandom random = new SecureRandom();

    public TokenEncryptionService(@Value("${app.security.encryption.key:}") String encryptionKey) {
        if (encryptionKey == null || encryptionKey.isBlank()) {
            throw new IllegalStateException(
                    "P2: biến môi trường TOKEN_ENCRYPTION_KEY đang trống. Đặt một khoá AES 32 ký tự "
                            + "(256-bit) thật. KHÔNG có giá trị mặc định — khoá mặc định trong source "
                            + "nghĩa là mọi OAuth token đều mã hoá bằng một khoá nằm trong git.");
        }
        byte[] keyBytes = encryptionKey.getBytes(StandardCharsets.UTF_8);
        // AES chỉ nhận 16/24/32 byte. Không tự cắt/đệm cho vừa: một khoá 20 ký tự bị đệm ngầm
        // thành 24 byte là một khoá YẾU HƠN thứ người vận hành nghĩ họ đã đặt.
        if (keyBytes.length != 16 && keyBytes.length != 24 && keyBytes.length != 32) {
            throw new IllegalStateException(
                    "P2: TOKEN_ENCRYPTION_KEY phải dài đúng 16, 24 hoặc 32 byte UTF-8 (khuyến nghị 32 = AES-256); "
                            + "giá trị hiện tại dài " + keyBytes.length + " byte.");
        }
        this.secretKey = new SecretKeySpec(keyBytes, "AES");
    }

    public String encryptToken(String token) {
        if (token == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LENGTH_BYTES];
            random.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] cipherText = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));

            byte[] out = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(cipherText, 0, out, iv.length, cipherText.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            // Không đưa `token` vào thông điệp — nó là bí mật, và log lỗi thường đi xa hơn DB.
            throw new IllegalStateException("Không mã hoá được integration token", e);
        }
    }

    public String decryptToken(String encryptedToken) {
        if (encryptedToken == null) {
            return null;
        }
        try {
            byte[] all = Base64.getDecoder().decode(encryptedToken);
            if (all.length <= IV_LENGTH_BYTES) {
                throw new IllegalArgumentException("ciphertext ngắn hơn cả IV");
            }
            byte[] iv = new byte[IV_LENGTH_BYTES];
            System.arraycopy(all, 0, iv, 0, IV_LENGTH_BYTES);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            return new String(cipher.doFinal(all, IV_LENGTH_BYTES, all.length - IV_LENGTH_BYTES),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Không giải mã được integration token", e);
        }
    }
}
