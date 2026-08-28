package xyz.hustlytasker.portal.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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
 * <p>Cố ý <b>không</b> có method sinh token: F09 chỉ ĐỌC token do phía nhân viên phát hành (F15 sẽ là nơi
 * tạo {@code ClientShareLink}). Thêm {@code generate()} ở đây sẽ là mời gọi một đường phát token nằm sai
 * module.
 */
public final class PortalTokenHasher {

    /** Class diagram: {@code TOKEN_RX 10..128 chars}. Chặn sớm trước khi chạm DB. */
    private static final int MIN_TOKEN_LENGTH = 10;
    private static final int MAX_TOKEN_LENGTH = 128;

    private PortalTokenHasher() {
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
