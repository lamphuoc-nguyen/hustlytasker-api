package xyz.hustlytasker.review.media;

import java.util.List;
import java.util.Map;

/**
 * Đọc một "asset object" của Mux (cùng một hình dạng dù đến từ REST response hay từ
 * {@code data} của webhook) thành {@link MuxAssetInfo}.
 *
 * <p>Tách riêng khỏi {@code MuxServiceImpl} vì hai đường vào dùng chung nó, và vì đây là phần
 * DUY NHẤT của tích hợp Mux có thể unit-test thuần (không mạng, không Spring context): đưa vào một
 * Map dựng tay, kỳ vọng một record ra.
 *
 * <p>Toàn bộ hàm ở đây <b>không bao giờ ném</b> vì thiếu trường. Webhook đến từ bên ngoài; một
 * trường vắng mặt không được phép biến thành 500 làm Mux retry vô hạn.
 *
 * <p><b>Không đọc codec ở đây.</b> Bản đầu tiên có đọc {@code tracks[].codec}, nhưng asset object
 * của Mux không hề có trường đó (kiểm trên hai asset thật, 2026-08-25 — xem {@link MuxAssetInfo}),
 * nên đoạn code ấy là code chết. Codec của file gốc lấy qua {@link MuxInputInfoReader}.
 */
public final class MuxAssetPayloadReader {

    private MuxAssetPayloadReader() {
    }

    public static MuxAssetInfo read(Map<String, Object> asset) {
        if (asset == null) {
            return new MuxAssetInfo(null, null, null, null, null, null, null, null, null);
        }
        Map<String, Object> videoTrack = firstTrackOfType(asset, "video");
        Double frameRate = firstNonNullDouble(
                asDouble(videoTrack == null ? null : videoTrack.get("max_frame_rate")),
                asDouble(asset.get("max_stored_frame_rate")));

        return new MuxAssetInfo(
                asString(asset.get("id")),
                readPlaybackId(asset),
                readDurationMs(asset),
                asInteger(videoTrack == null ? null : videoTrack.get("max_width")),
                asInteger(videoTrack == null ? null : videoTrack.get("max_height")),
                fpsNumerator(frameRate),
                fpsDenominator(frameRate),
                asString(asset.get("status")),
                readFirstErrorMessage(asset));
    }

    /**
     * {@code errors.messages[0]} — lý do Mux từ chối, nguyên văn để hiển thị cho người up.
     * Hình dạng: {@code "errors": {"type": "invalid_input", "messages": ["..."]}}.
     */
    private static String readFirstErrorMessage(Map<String, Object> asset) {
        if (!(asset.get("errors") instanceof Map<?, ?> errors)) {
            return null;
        }
        if (!(errors.get("messages") instanceof List<?> messages) || messages.isEmpty()) {
            return null;
        }
        return asString(messages.get(0));
    }

    /**
     * Mux trả mảng {@code playback_ids}; F06 luôn tạo asset với đúng một policy {@code signed}, nên
     * ưu tiên lấy id có policy đó. Nếu vì lý do nào đó không thấy (asset tạo tay trên dashboard
     * chẳng hạn) thì lấy id đầu tiên còn hơn trả null và làm version kẹt mãi ở PROCESSING.
     */
    private static String readPlaybackId(Map<String, Object> asset) {
        List<Map<String, Object>> playbackIds = asListOfMaps(asset.get("playback_ids"));
        if (playbackIds.isEmpty()) {
            return null;
        }
        for (Map<String, Object> playback : playbackIds) {
            if ("signed".equals(asString(playback.get("policy")))) {
                return asString(playback.get("id"));
            }
        }
        return asString(playbackIds.get(0).get("id"));
    }

    /** Mux đo bằng giây (số thực); cột {@code durationMs} của ta là mili-giây nguyên. */
    private static Integer readDurationMs(Map<String, Object> asset) {
        Double seconds = asDouble(asset.get("duration"));
        if (seconds == null) {
            return null;
        }
        return (int) Math.round(seconds * 1000);
    }

    /**
     * Mux trả fps dạng số thực (vd 29.97). Schema lưu phân số nguyên.
     * Quy ước: nhân 1000 rồi rút gọn bằng ƯCLN — {@code 29.97 -> 2997/100}, đúng bằng số Mux báo.
     * KHÔNG cố đoán về {@code 30000/1001}: đó là suy diễn về ý định của nguồn, không phải số đo.
     */
    private static Integer fpsNumerator(Double frameRate) {
        if (frameRate == null) {
            return null;
        }
        long numerator = Math.round(frameRate * 1000);
        long divisor = gcd(numerator, 1000);
        return (int) (numerator / divisor);
    }

    private static Integer fpsDenominator(Double frameRate) {
        if (frameRate == null) {
            return null;
        }
        long numerator = Math.round(frameRate * 1000);
        long divisor = gcd(numerator, 1000);
        return (int) (1000 / divisor);
    }

    private static long gcd(long a, long b) {
        return b == 0 ? Math.max(a, 1) : gcd(b, a % b);
    }

    private static Map<String, Object> firstTrackOfType(Map<String, Object> asset, String type) {
        for (Map<String, Object> track : asListOfMaps(asset.get("tracks"))) {
            if (type.equals(asString(track.get("type")))) {
                return track;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asListOfMaps(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream()
                .filter(Map.class::isInstance)
                .map(item -> (Map<String, Object>) item)
                .toList();
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Integer asInteger(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return (int) Double.parseDouble(text);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Double asDouble(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Double.parseDouble(text);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Double firstNonNullDouble(Double first, Double second) {
        return first != null ? first : second;
    }
}
