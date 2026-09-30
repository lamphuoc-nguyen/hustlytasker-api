package xyz.hustlytasker.review.util;

import xyz.hustlytasker.review.entity.ReviewMediaKind;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Nhận diện loại file bằng vài byte đầu, không tin {@code Content-Type} hay đuôi file do client khai.
 *
 * <p><b>Phạm vi có ý thức:</b> A4 chốt "nhận MỌI định dạng video" vì Mux tự transcode được gần như
 * mọi thứ. Nên nhiệm vụ ở đây KHÔNG phải là allow-list codec, mà chỉ là chặn đúng một chuyện: một
 * file hoàn toàn không phải media (script, zip, exe) được đặt tên {@code .mp4} rồi tuồn lên R2 và
 * đẩy sang Mux. Vì vậy danh sách dưới đây cố tình rộng và sẽ bỏ lọt một số container hiếm — với
 * chúng, người gác cổng thật là Mux: nó sẽ trả {@code video.asset.errored} và version sang FAILED.
 *
 * <p>Đọc từ R2 bằng range-request vài chục byte (xem {@code R2Storage.readHead}) — không tải file về VPS.
 */
public final class MagicByteSniffer {

    /** Đủ để chứa mọi chữ ký dưới đây, kể cả 'ftyp' của ISO-BMFF nằm ở offset 4. */
    public static final int BYTES_NEEDED = 32;

    private MagicByteSniffer() {
    }

    /**
     * @return true nếu vài byte đầu trông giống media khớp với {@code expected}. Dữ liệu rỗng/quá
     * ngắn trả false — "chưa đọc được gì" không được coi là hợp lệ.
     */
    public static boolean looksLike(byte[] head, ReviewMediaKind expected) {
        if (head == null || head.length < 4) {
            return false;
        }
        return switch (expected) {
            case VIDEO -> looksLikeVideo(head);
            case IMAGE -> looksLikeImage(head);
            // VX-E07: every PDF starts with "%PDF-" (ISO 32000, 7.5.2).
            case PDF -> head.length >= 5 && matchesAscii(head, 0, "%PDF-");
        };
    }

    private static boolean looksLikeVideo(byte[] head) {
        // ISO Base Media File Format: mp4, mov, m4v, 3gp — 'ftyp' ở offset 4.
        if (head.length >= 8 && matchesAscii(head, 4, "ftyp")) {
            return true;
        }
        // Matroska / WebM (EBML header).
        if (matches(head, 0, 0x1A, 0x45, 0xDF, 0xA3)) {
            return true;
        }
        // RIFF....AVI
        if (matchesAscii(head, 0, "RIFF") && head.length >= 12 && matchesAscii(head, 8, "AVI ")) {
            return true;
        }
        // MPEG program/transport stream, và MPEG-1/2 video elementary stream.
        if (matches(head, 0, 0x00, 0x00, 0x01, 0xBA) || matches(head, 0, 0x00, 0x00, 0x01, 0xB3)) {
            return true;
        }
        if (head[0] == 0x47) {
            // MPEG-TS: sync byte 0x47 mỗi 188 byte. Chỉ có byte đầu để nhìn nên đây là phỏng đoán
            // rộng — chấp nhận được theo A4, Mux vẫn là người phán quyết cuối.
            return true;
        }
        // Flash Video.
        if (matchesAscii(head, 0, "FLV")) {
            return true;
        }
        // Ogg (có thể chứa Theora).
        return matchesAscii(head, 0, "OggS");
    }

    /**
     * Voice notes on review comments (Timeliner's mic): WebM/Matroska and Ogg (what browsers record), ISO-BMFF (m4a),
     * MP3 and WAV. Same idea as video — keep out what isn't media at all, not police codecs.
     */
    public static boolean looksLikeAudio(byte[] head) {
        if (head == null || head.length < 4) {
            return false;
        }
        if (matches(head, 0, 0x1A, 0x45, 0xDF, 0xA3) || matchesAscii(head, 0, "OggS")) {
            return true; // WebM / Matroska, Ogg
        }
        if (head.length >= 8 && matchesAscii(head, 4, "ftyp")) {
            return true; // m4a / mp4 audio
        }
        if (matchesAscii(head, 0, "ID3") || ((head[0] & 0xFF) == 0xFF && (head[1] & 0xE0) == 0xE0)) {
            return true; // MP3 (tagged, or a bare frame sync)
        }
        return matchesAscii(head, 0, "RIFF") && head.length >= 12 && matchesAscii(head, 8, "WAVE");
    }

    private static boolean looksLikeImage(byte[] head) {
        if (matches(head, 0, 0xFF, 0xD8, 0xFF)) {
            return true; // JPEG
        }
        if (matches(head, 0, 0x89, 0x50, 0x4E, 0x47)) {
            return true; // PNG
        }
        if (matchesAscii(head, 0, "GIF8")) {
            return true;
        }
        if (matchesAscii(head, 0, "RIFF") && head.length >= 12 && matchesAscii(head, 8, "WEBP")) {
            return true;
        }
        if (matches(head, 0, 0x42, 0x4D)) {
            return true; // BMP
        }
        // TIFF (little/big endian).
        if (matches(head, 0, 0x49, 0x49, 0x2A, 0x00) || matches(head, 0, 0x4D, 0x4D, 0x00, 0x2A)) {
            return true;
        }
        // AVIF/HEIC dùng chung ISO-BMFF với video — 'ftyp' + brand ở offset 8.
        if (head.length >= 12 && matchesAscii(head, 4, "ftyp")) {
            String brand = new String(Arrays.copyOfRange(head, 8, 12), StandardCharsets.US_ASCII);
            return brand.startsWith("avif") || brand.startsWith("heic") || brand.startsWith("mif1");
        }
        return false;
    }

    private static boolean matches(byte[] head, int offset, int... signature) {
        if (head.length < offset + signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((head[offset + i] & 0xFF) != signature[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesAscii(byte[] head, int offset, String ascii) {
        byte[] expected = ascii.getBytes(StandardCharsets.US_ASCII);
        if (head.length < offset + expected.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if (head[offset + i] != expected[i]) {
                return false;
            }
        }
        return true;
    }
}
