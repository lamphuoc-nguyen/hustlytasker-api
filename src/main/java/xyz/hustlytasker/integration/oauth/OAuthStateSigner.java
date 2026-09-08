package xyz.hustlytasker.integration.oauth;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;

/**
 * Ký/xác thực tham số {@code state} của luồng OAuth connect (Google Drive, và các provider sau).
 *
 * <h2>Vì sao cần state ký, không chỉ một chuỗi ngẫu nhiên</h2>
 * {@code redirect_uri} của OAuth bắt buộc là một chuỗi TĨNH đã đăng ký trước với provider — không
 * thể mang {@code workspaceId} trong path (`PROMPT_P_REMAINING.md` MỤC 3, Giai đoạn E). `state` là
 * kênh DUY NHẤT còn lại để callback (một request TĨNH, không path variable) biết đang nối token cho
 * workspace nào. Ký bằng HMAC để callback phát hiện được state bị sửa (đổi workspaceId sang một
 * workspace khác của cùng kẻ tấn công) — một state không ký chỉ là một tham số client tự do gửi lên.
 *
 * <p><b>Không phải một cơ chế CSRF hoàn chỉnh một mình nó</b>: callback còn phải
 * {@code verifyAccess(MEMBER)} bằng userId của cookie phiên HIỆN TẠI (không tin userId trong state)
 * trước khi ghi bất kỳ hàng nào — hai lớp cùng đóng, thiếu một lớp là không đủ.
 *
 * <p>Tái dùng khoá {@code TOKEN_ENCRYPTION_KEY} đã bắt buộc sẵn cho module này (không thêm biến môi
 * trường mới) — nhưng dùng để KÝ (HMAC), không phải để MÃ HOÁ: {@code state} không mang bí mật, chỉ
 * cần chống giả mạo/sửa đổi.
 */
@Slf4j
@Component
public class OAuthStateSigner {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final java.time.Duration STATE_TTL = java.time.Duration.ofMinutes(10);

    private final SecretKeySpec signingKey;
    private final Clock clock;

    public OAuthStateSigner(@Value("${app.security.encryption.key:}") String encryptionKey, Clock clock) {
        if (encryptionKey == null || encryptionKey.isBlank()) {
            throw new IllegalStateException(
                    "P2: TOKEN_ENCRYPTION_KEY đang trống — cần cho cả mã hoá token lẫn ký state OAuth. "
                            + "Xem TokenEncryptionService.");
        }
        this.signingKey = new SecretKeySpec(encryptionKey.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
        this.clock = clock;
    }

    /** {@code workspaceId|userId|exp}, ký, base64url — an toàn để đặt thẳng vào query string. */
    public String sign(String workspaceId, String userId) {
        long exp = Instant.now(clock).plus(STATE_TTL).getEpochSecond();
        String payload = workspaceId + "|" + userId + "|" + exp;
        String signature = hmac(payload);
        String raw = payload + "|" + signature;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** @return claim đã xác thực (chữ ký khớp và chưa hết hạn), hoặc rỗng nếu state hỏng theo bất kỳ nghĩa nào. */
    public java.util.Optional<Claims> verify(String state) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(state), StandardCharsets.UTF_8);
            String[] parts = raw.split("\\|", 4);
            if (parts.length != 4) {
                return java.util.Optional.empty();
            }
            String workspaceId = parts[0];
            String userId = parts[1];
            long exp = Long.parseLong(parts[2]);
            String signature = parts[3];

            String payload = workspaceId + "|" + userId + "|" + exp;
            if (!constantTimeEquals(hmac(payload), signature)) {
                log.warn("P2: state OAuth có chữ ký không khớp — có thể bị sửa hoặc giả mạo");
                return java.util.Optional.empty();
            }
            if (Instant.now(clock).getEpochSecond() > exp) {
                log.info("P2: state OAuth đã hết hạn (TTL {} phút)", STATE_TTL.toMinutes());
                return java.util.Optional.empty();
            }
            return java.util.Optional.of(new Claims(workspaceId, userId));
        } catch (Exception e) {
            log.warn("P2: state OAuth không giải mã được: {}", e.getMessage());
            return java.util.Optional.empty();
        }
    }

    public record Claims(String workspaceId, String userId) {}

    private String hmac(String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(signingKey);
            byte[] out = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("Không ký được state OAuth", e);
        }
    }

    // So sánh không rò rỉ thời gian xử lý — chống timing attack dò từng byte chữ ký đúng.
    private static boolean constantTimeEquals(String a, String b) {
        return java.security.MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
