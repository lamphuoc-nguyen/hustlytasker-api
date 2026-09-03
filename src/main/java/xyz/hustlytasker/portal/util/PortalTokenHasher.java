package xyz.hustlytasker.portal.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * sha256 cho token của client portal. Chỉ hash được lưu vào {@code ClientShareLink.tokenHash}; token thô
 * chỉ tồn tại trong URL của khách và không bao giờ nằm trong DB hay log.
 *
 * <p><b>Vì sao trùng chức năng với {@code review.util.GuestTokenGenerator.hash} mà vẫn viết lại:</b> module
 * {@code review} hiện <b>không expose NamedInterface nào</b>, nên {@code portal} không thể phụ thuộc vào nó.
 * Hai lựa chọn còn lại đều tệ hơn 10 dòng trùng lặp này: mở ranh giới của {@code review} chỉ để lấy một hàm
 * băm (kéo theo cả module vào đồ thị phụ thuộc của {@code portal} vì một tiện ích), hoặc nhấc
 * {@code GuestTokenGenerator} sang {@code common::util} — tức sửa code đã có test của F08 để phục vụ F09.
 * Nếu sau này {@code portal} có lý do thật để phụ thuộc {@code review} (cầu nối screening, §0.1), hãy gộp
 * hai chỗ này lại cùng lượt đó.
 *
 * <p>F15 Giai đoạn B (2026-09-01): thêm {@code generate()} — đúng nơi comment gốc ở trên dự đoán ("F15 sẽ
 * là nơi tạo ClientShareLink"). msg#28 vẽ {@code randomBytes(9) base64url} — 9 byte ngẫu nhiên, base64url
 * KHÔNG padding (khác {@code GuestTokenGenerator.generate()} của F08, vốn sinh 32 byte rồi hex-encode cho
 * {@code GuestSession}/{@code ShareLinkUnlock} — hai không gian token khác nhau, không có lý do gì phải
 * cùng hình dạng). 9 byte base64url không padding = 12 ký tự, nằm gọn trong {@code [MIN_TOKEN_LENGTH,
 * MAX_TOKEN_LENGTH]} nên {@link #isWellFormed} vẫn chấp nhận được token do chính hàm này sinh ra.
 */
public final class PortalTokenHasher {

    /** Class diagram: {@code TOKEN_RX 10..128 chars}. Chặn sớm trước khi chạm DB. */
    private static final int MIN_TOKEN_LENGTH = 10;
    private static final int MAX_TOKEN_LENGTH = 128;

    /** msg#28 — nguyên văn "randomBytes(9)". */
    private static final int RANDOM_TOKEN_BYTES = 9;

    /**
     * H7 — token mở khoá dài hơn hẳn token của link (9 byte), và đó là cố ý.
     *
     * <p>Hai token này chịu hai loại tấn công khác nhau. Token của link do msg#28 quy định 9 byte và nó
     * đứng sau {@code isPortalGateAllowed} 60/phút/IP; token mở khoá thì là <b>bằng chứng đã qua cổng
     * mật khẩu</b> — đoán được nó là bỏ qua luôn mật khẩu, tức bỏ qua đúng thứ H7 sinh ra để dựng. 32
     * byte là con số {@code GuestTokenGenerator} của F08 dùng cho cùng vai trò
     * ({@code ShareLinkUnlock}/{@code GuestSession}), nên đây là bám tiền lệ chứ không phải chọn bừa.
     */
    private static final int UNLOCK_TOKEN_BYTES = 32;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private PortalTokenHasher() {
    }

    /** msg#28 — token thô mới cho một {@code ClientShareLink}. Chỉ tồn tại trong response, không lưu DB. */
    public static String generate() {
        byte[] randomBytes = new byte[RANDOM_TOKEN_BYTES];
        SECURE_RANDOM.nextBytes(randomBytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
    }

    /**
     * H7 — token mở khoá mới cho một {@code ClientShareLinkUnlock}. Hex 64 ký tự, đúng hình dạng
     * {@code GuestTokenGenerator.generate()} của F08.
     *
     * <p><b>Method RIÊNG, không tái dùng {@link #generate()}</b>: hai không gian token khác nhau, khác
     * độ dài, khác vòng đời, và gộp chúng lại sẽ khiến một lần đổi kích thước token của link âm thầm
     * làm yếu token mở khoá — đúng loại phụ thuộc ngầm mà javadoc class này đã cảnh báo khi giải thích
     * vì sao {@code portal} không dùng chung hàm băm với {@code review}.
     */
    public static String generateUnlockToken() {
        byte[] randomBytes = new byte[UNLOCK_TOKEN_BYTES];
        SECURE_RANDOM.nextBytes(randomBytes);
        return HexFormat.of().formatHex(randomBytes);
    }

    /**
     * Token phải là chuỗi 10–128 ký tự không khoảng trắng. Sai định dạng là một trong các nhánh
     * "uniform failure" của msg#4 — người gọi phải quy nó về đúng {@code PORTAL_LINK_UNAVAILABLE} như
     * mọi lỗi khác, không được trả mã riêng.
     */
    public static boolean isWellFormed(String rawToken) {
        if (rawToken == null) {
            return false;
        }
        int len = rawToken.length();
        if (len < MIN_TOKEN_LENGTH || len > MAX_TOKEN_LENGTH) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            if (Character.isWhitespace(rawToken.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    public static String hash(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 là bắt buộc trong mọi JRE — nếu thiếu thì môi trường hỏng, không phải lỗi input.
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
