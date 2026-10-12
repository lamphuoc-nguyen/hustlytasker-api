package xyz.hustlytasker.review.storage;

import xyz.hustlytasker.review.util.MagicByteSniffer;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * AF C1 (OPEN_ITEMS N45 (1), D-AF-11) — kiểu media của file review: nhận mime nào lúc initiate, và ký GET với kiểu nào.
 *
 * <p><b>Allowlist ảnh = đúng tập {@link MagicByteSniffer} nhận ra</b> (JPEG, PNG, GIF, WebP, BMP, TIFF, AVIF, HEIC/HEIF). Khai
 * và sniff vì thế không lệch nhau: mime nào qua initiate thì có chữ ký để sniff lúc complete. Đó là hợp của allowlist hệ cũ
 * ({@code media-constants.ts:20}) với HEIC/HEIF/TIFF mà Java đang nhận qua tiền tố {@code image/} — không lượt upload ảnh raster
 * nào đang chạy bị chặn; chỉ SVG (tài liệu mang được {@code <script>}) và loại lạ bị loại. Bí danh Windows {@code image/jpg}/
 * {@code image/pjpeg} được NHẬN nhưng lưu và phục vụ lại dạng chuẩn — y như hệ cũ.
 *
 * <p><b>Kiểu phục vụ là chốt thật, không phải kiểu khai.</b> Presigner không ký {@code Content-Type} của PUT, nên R2 lưu kiểu
 * client tự đặt: một file mở đầu bằng magic PNG (qua sniff) mà PUT kèm {@code text/html} vẫn chạy như trang HTML trên domain R2
 * dùng chung mọi tenant. {@link #servedContentType} là thứ đi vào {@link R2Storage#presignViewObject} ở mọi presign GET inline.
 *
 * <p>Nằm ở gói {@code storage} (NamedInterface) chứ không ở {@code util}: {@code portal} cũng presign inline bản gốc review và
 * chỉ được phép phụ thuộc {@code review::storage}.
 */
public final class ReviewMediaTypes {

    /** Kiểu trình duyệt không bao giờ tự hiển thị — mime ngoài allowlist (hàng cũ trước bản vá) rơi về đây. */
    public static final String OPAQUE = "application/octet-stream";

    private static final Map<String, String> IMAGE_CANONICAL = Map.ofEntries(
            Map.entry("image/jpeg", "image/jpeg"),
            Map.entry("image/jpg", "image/jpeg"),
            Map.entry("image/pjpeg", "image/jpeg"),
            Map.entry("image/png", "image/png"),
            Map.entry("image/gif", "image/gif"),
            Map.entry("image/webp", "image/webp"),
            Map.entry("image/bmp", "image/bmp"),
            Map.entry("image/tiff", "image/tiff"),
            Map.entry("image/avif", "image/avif"),
            Map.entry("image/heic", "image/heic"),
            Map.entry("image/heif", "image/heif"));

    /** Voice notes on review comments — the formats browsers record and phones export. Key → canonical mime. */
    private static final Map<String, String> AUDIO_CANONICAL = Map.ofEntries(
            Map.entry("audio/webm", "audio/webm"),
            Map.entry("audio/ogg", "audio/ogg"),
            Map.entry("audio/mp4", "audio/mp4"),
            Map.entry("audio/m4a", "audio/mp4"),
            Map.entry("audio/x-m4a", "audio/mp4"),
            Map.entry("audio/aac", "audio/mp4"),
            Map.entry("audio/mpeg", "audio/mpeg"),
            Map.entry("audio/mp3", "audio/mpeg"),
            Map.entry("audio/wav", "audio/wav"),
            Map.entry("audio/x-wav", "audio/wav"),
            Map.entry("audio/wave", "audio/wav"));

    /** Video vẫn nhận mọi định dạng (A4) — chỉ ép đúng dạng token để giá trị đi vào header không mang được ký tự lạ. */
    private static final Pattern VIDEO_MIME = Pattern.compile("video/[a-z0-9][a-z0-9.+-]{0,100}");

    private ReviewMediaTypes() {
    }

    /** VX-E07 — the one document type a review version may be. */
    public static final String PDF = "application/pdf";

    /** @return true when {@code mimeType} is a PDF (the only document review takes). */
    public static boolean isPdf(String mimeType) {
        return PDF.equals(base(mimeType));
    }

    /** @return mime chuẩn nếu {@code mimeType} là ảnh trong allowlist, ngược lại {@code null} */
    public static String canonicalImageMime(String mimeType) {
        String base = base(mimeType);
        return base == null ? null : IMAGE_CANONICAL.get(base);
    }

    /** @return the canonical mime when {@code mimeType} is an allowed voice-note format, else {@code null}. */
    public static String canonicalAudioMime(String mimeType) {
        String base = base(mimeType);
        return base == null ? null : AUDIO_CANONICAL.get(base);
    }

    /** Giá trị {@code response-content-type} cho một object review/ảnh đính kèm có mime đã lưu là {@code storedMime}. */
    public static String servedContentType(String storedMime) {
        String image = canonicalImageMime(storedMime);
        if (image != null) {
            return image;
        }
        String audio = canonicalAudioMime(storedMime);
        if (audio != null) {
            return audio;
        }
        String base = base(storedMime);
        return base != null && VIDEO_MIME.matcher(base).matches() ? base : OPAQUE;
    }

    private static String base(String mimeType) {
        if (mimeType == null) {
            return null;
        }
        String base = mimeType.trim().toLowerCase(Locale.ROOT);
        int semicolon = base.indexOf(';');
        return semicolon >= 0 ? base.substring(0, semicolon).trim() : base;
    }
}
