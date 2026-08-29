package xyz.hustlytasker.notification.util;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Optional;

/**
 * F12 msg#69-71 — token cho link "huỷ nhận email" trong mỗi email thông báo/digest.
 *
 * <p><b>Vì sao là JWT chứ không phải token lưu DB như F08.</b> Tiền lệ gần nhất của dự án
 * ({@code GuestSubscription.unsubscribeToken}) là một chuỗi ngẫu nhiên tra ngược trong DB — nhưng bảng
 * {@code NotificationPreference} KHÔNG có cột token nào, và §1.1 cấm bịa cột schema không có. Sequence của
 * diagram cũng nói thẳng {@code token JWT là auth, không cần session}. Chữ ký thay chỗ của tra-bảng: không
 * thêm cột, không thêm migration, không thêm một dòng DB cho mỗi email gửi đi.
 *
 * <p><b>Vì sao KHÔNG dùng lại {@code JwtUtil}.</b> {@code generateAccessToken} mang các claim
 * {@code role}/{@code sessionVersion}/{@code activeProfileId} vô nghĩa với một link ẩn danh dùng đúng một
 * việc; và quan trọng hơn, hai loại token phải KHÔNG thay thế được cho nhau. Claim {@code purpose} ở đây là
 * thứ làm việc đó: một access token của phiên đăng nhập không có claim này nên bị từ chối ở
 * {@link #verify(String)}, và ngược lại token này không thoả bộ lọc JWT của {@code SecurityConfig} vì thiếu
 * {@code sessionVersion}. Dùng chung {@code JWT_SECRET} là có chủ ý — cùng một bí mật, hai không gian token
 * tách biệt bằng claim, đúng kỷ luật hai-không-gian-token mà {@code portal/package-info.java} đã lập.
 *
 * <p><b>TTL 30 ngày, KHÔNG phải "ngắn hạn".</b> Checklist Giai đoạn A viết "short-lived"; viết code mới thấy
 * điều đó hỏng đúng mục đích của link: một người đọc email digest sau kỳ nghỉ hai tuần mà bấm vào link hết
 * hạn thì thứ duy nhất còn lại cho họ là nút "báo spam". Tiền lệ F08 cho đúng nhu cầu này là token KHÔNG hết
 * hạn; 30 ngày là mức thoả hiệp — vẫn có hạn (khác F08) nhưng dài hơn vòng đời của một email. Đổi được qua
 * {@code app.notification.unsubscribe-token-ttl-days} mà không cần build lại.
 *
 * <p><b>Token này KHÔNG phải bí mật cấp cao</b> — thứ nó cho phép là TẮT email của chính chủ nhân nó, không
 * đọc được gì và không ghi được gì khác. Rate limit ở endpoint
 * ({@code RateLimitService.isNotificationUnsubscribeAllowed}) là để chặn quét chữ ký hàng loạt, không phải để
 * bảo vệ một tài sản.
 */
@Slf4j
@Component
public class NotificationUnsubscribeTokenUtil {

    /** Tên claim và giá trị duy nhất được chấp nhận — xem javadoc class về vì sao nó là cái khoá của thiết kế. */
    private static final String PURPOSE_CLAIM = "purpose";
    private static final String PURPOSE_UNSUBSCRIBE = "notification-unsubscribe";

    private final SecretKey secretKey;
    private final long ttlMillis;

    public NotificationUnsubscribeTokenUtil(
            @Value("${app.jwt.secret}") String secret,
            @Value("${app.notification.unsubscribe-token-ttl-days:30}") long ttlDays
    ) {
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < 32) {
            // Fail-fast cùng lý lẽ JwtUtil: một key thiếu entropy được đệm cho đủ độ dài vẫn boot bình
            // thường và chỉ lộ ra sau khi đã ký thật. Kiểm ở đây nữa (thay vì tin JwtUtil đã kiểm hộ) vì
            // hai component đọc cùng một property nhưng không có ràng buộc nào bắt cả hai cùng tồn tại.
            throw new IllegalStateException(
                    "app.jwt.secret (JWT_SECRET) phải có ít nhất 32 byte (256 bit) sau khi encode UTF-8, "
                            + "hiện chỉ có " + keyBytes.length + " byte.");
        }
        this.secretKey = Keys.hmacShaKeyFor(keyBytes);
        this.ttlMillis = ttlDays * 24L * 60L * 60L * 1000L;
    }

    /** Ký một link huỷ đăng ký cho {@code userId}. Nhúng vào cuối mỗi email thông báo/digest. */
    public String mint(String userId) {
        Date now = new Date();
        return Jwts.builder()
                .subject(userId)
                .claim(PURPOSE_CLAIM, PURPOSE_UNSUBSCRIBE)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + ttlMillis))
                .signWith(secretKey)
                .compact();
    }

    /**
     * msg#69-70 — trả về {@code userId} nếu token hợp lệ, {@code Optional.empty()} cho MỌI lý do hỏng (sai
     * chữ ký, hết hạn, sai định dạng, thiếu/sai claim {@code purpose}, thiếu subject).
     *
     * <p>Gộp mọi lý do vào một câu trả lời là có chủ ý: người bấm link không làm gì được với thông tin "chữ
     * ký sai" so với "hết hạn", còn kẻ dò token thì phân biệt được hai thứ đó là có thêm một kênh đo. Lý do
     * thật ghi ở log để tra.
     */
    public Optional<String> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(secretKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            if (!PURPOSE_UNSUBSCRIBE.equals(claims.get(PURPOSE_CLAIM, String.class))) {
                // Đây là nhánh chặn một access token của phiên đăng nhập bị đem dùng làm link huỷ đăng ký —
                // cùng bí mật ký nên chữ ký của nó HỢP LỆ, chỉ claim này phân biệt được hai loại.
                log.warn("[F12] Unsubscribe token từ chối: sai purpose claim");
                return Optional.empty();
            }
            String userId = claims.getSubject();
            return (userId == null || userId.isBlank()) ? Optional.empty() : Optional.of(userId);
        } catch (Exception e) {
            log.warn("[F12] Unsubscribe token không hợp lệ: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
