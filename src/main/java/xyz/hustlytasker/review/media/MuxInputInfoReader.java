package xyz.hustlytasker.review.media;

import java.util.List;
import java.util.Map;

/**
 * Đọc response của {@code GET /video/v1/assets/{id}/input-info} thành {@link MuxInputCodecs}.
 *
 * <p>Tách khỏi {@code MuxServiceImpl} vì cùng lý do như {@link MuxAssetPayloadReader}: đây là phần
 * unit-test được (không mạng, không Spring context), và hình dạng response là thứ duy nhất đáng
 * kiểm — nó lồng sâu hơn asset object và <b>không giống</b> nó ở hai điểm dễ chép nhầm:
 *
 * <ul>
 *   <li>{@code data} là một <b>mảng</b> (một phần tử cho mỗi input), không phải object;</li>
 *   <li>trường tên là {@code encoding}, không phải {@code codec}, và nằm trong
 *       {@code file.tracks[]} chứ không phải {@code tracks[]}.</li>
 * </ul>
 *
 * <p>Hình dạng thật, chép từ response của một asset thật ngày 2026-08-25:
 *
 * <pre>
 * { "data": [ { "settings": {...},
 *               "file": { "container_format": "mov,mp4,m4a,3gp,3g2,mj2",
 *                         "tracks": [ {"type":"video","encoding":"h264","width":368,"height":640,...},
 *                                     {"type":"audio","encoding":"aac","sample_rate":44100,...} ] } } ] }
 * </pre>
 *
 * <p>Không bao giờ ném vì thiếu trường — cùng lý lẽ với {@code MuxAssetPayloadReader}.
 */
public final class MuxInputInfoReader {

    private MuxInputInfoReader() {
    }

    public static MuxInputCodecs read(Map<?, ?> response) {
        if (response == null) {
            return MuxInputCodecs.UNKNOWN;
        }
        // Nhiều input thì lấy cái đầu: F06 luôn tạo asset từ ĐÚNG MỘT url R2 (xem createAssetFromUrl),
        // nên phần tử thứ hai chỉ xuất hiện nếu ai đó đổi hình dạng request — lúc đó lấy cái đầu vẫn
        // là bản gốc, còn các input sau là overlay/subtitle.
        List<Map<String, Object>> inputs = asListOfMaps(response.get("data"));
        if (inputs.isEmpty()) {
            return MuxInputCodecs.UNKNOWN;
        }
        Object file = inputs.get(0).get("file");
        if (!(file instanceof Map<?, ?> fileMap)) {
            return MuxInputCodecs.UNKNOWN;
        }
        List<Map<String, Object>> tracks = asListOfMaps(fileMap.get("tracks"));
        return new MuxInputCodecs(encodingOfType(tracks, "video"), encodingOfType(tracks, "audio"));
    }

    private static String encodingOfType(List<Map<String, Object>> tracks, String type) {
        for (Map<String, Object> track : tracks) {
            if (type.equals(asString(track.get("type")))) {
                return asString(track.get("encoding"));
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
}
