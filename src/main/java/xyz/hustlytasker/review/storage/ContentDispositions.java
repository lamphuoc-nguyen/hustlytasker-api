package xyz.hustlytasker.review.storage;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;

/**
 * RV H3 — giá trị {@code Content-Disposition: attachment} cho URL tải ký sẵn của R2 ({@code response-content-disposition}).
 *
 * <p>Hai tham số theo RFC 6266: {@code filename="…"} là bản ASCII thay thế cho trình duyệt cũ (bỏ dấu tiếng Việt, ký tự
 * không in được / {@code "} / {@code \} thành {@code _} — không bẻ được header), {@code filename*=UTF-8''…} là tên thật
 * percent-encode theo RFC 5987. Trình duyệt hiện đại ưu tiên {@code filename*} nên tên tiếng Việt về máy nguyên vẹn — khác
 * {@code safeFilename} của portal (chỉ giữ ASCII, "Bản cuối" thành "B_n cu_i").
 */
public final class ContentDispositions {

    private static final String FALLBACK_NAME = "download";

    private ContentDispositions() {
    }

    public static String attachment(String fileName) {
        String name = fileName == null || fileName.isBlank() ? FALLBACK_NAME : fileName;
        return "attachment; filename=\"" + asciiFallback(name) + "\"; filename*=UTF-8''" + rfc5987(name);
    }

    static String asciiFallback(String name) {
        String stripped = Normalizer.normalize(name, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .replace('đ', 'd')
                .replace('Đ', 'D');
        StringBuilder out = new StringBuilder(stripped.length());
        for (char c : stripped.toCharArray()) {
            out.append(c >= 0x20 && c <= 0x7E && c != '"' && c != '\\' ? c : '_');
        }
        return out.toString().isBlank() ? FALLBACK_NAME : out.toString();
    }

    /** RFC 5987 {@code attr-char} giữ nguyên, mọi byte UTF-8 còn lại thành {@code %XX}. */
    static String rfc5987(String name) {
        StringBuilder out = new StringBuilder();
        for (byte b : name.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || "!#$&+-.^_`|~".indexOf(c) >= 0) {
                out.append((char) c);
            } else {
                out.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
            }
        }
        return out.toString();
    }
}
