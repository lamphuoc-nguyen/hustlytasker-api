package xyz.hustlytasker.mcp.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Sinh, băm và hiển thị token MCP (D-BG7-4).
 *
 * <p>Token = {@value #PREFIX} + 32 byte ngẫu nhiên base64url (không padding) — tiền tố cố định để quét rò rỉ và nhận ra
 * trong log. Lưu SHA-256 hex của CẢ chuỗi, không salt: 256 bit ngẫu nhiên thì không có từ điển nào để dò, cùng lập luận
 * {@code JwtUtil.hashToken} cho refresh token.
 */
public final class McpTokens {

    public static final String PREFIX = "htk_mcp_";

    private static final SecureRandom RANDOM = new SecureRandom();

    private McpTokens() {
    }

    public static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 không có trong JVM", e);
        }
    }

    /** {@code htk_mcp_...AbCd} — đủ để người dùng nhận ra token nào, không đủ để dò. */
    public static String displayHint(String token) {
        return PREFIX + "..." + token.substring(token.length() - 4);
    }
}
