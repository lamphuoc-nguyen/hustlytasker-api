package xyz.hustlytasker.review.media;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Đọc {@code GET /video/v1/assets/{id}/input-info} — nguồn DUY NHẤT của codec file gốc.
 *
 * <p><b>Payload dưới đây chép từ một response thật</b>, bắt được ngày 2026-08-25 từ asset
 * {@code nIBTUmQf…} do phiên chạy live tạo ra (chỉ lược bỏ presigned URL trong {@code settings} vì
 * nó chứa chữ ký). Đây là điểm khác biệt so với bài học của {@code MuxAssetPayloadReaderTest}: ở đó
 * payload được suy đoán và suy đoán ấy sai suốt nhiều tháng.
 */
class MuxInputInfoReaderTest {

    /** Nguyên văn hình dạng Mux trả về, kể cả những khoá reader không dùng. */
    private Map<String, Object> realResponse() {
        Map<String, Object> videoTrack = new LinkedHashMap<>();
        videoTrack.put("width", 368);
        videoTrack.put("type", "video");
        videoTrack.put("height", 640);
        videoTrack.put("frame_rate", 30);
        videoTrack.put("encoding", "h264");
        videoTrack.put("duration", 7.733333);

        Map<String, Object> audioTrack = new LinkedHashMap<>();
        audioTrack.put("type", "audio");
        audioTrack.put("sample_rate", 44100);
        audioTrack.put("encoding", "aac");
        audioTrack.put("duration", 7.708005);
        audioTrack.put("channels", 1);

        Map<String, Object> file = new LinkedHashMap<>();
        file.put("tracks", List.of(videoTrack, audioTrack));
        file.put("container_format", "mov,mp4,m4a,3gp,3g2,mj2");

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("settings", Map.of("url", "https://hustly-review.example.r2.cloudflarestorage.com/reviews/..."));
        input.put("file", file);

        return Map.of("data", List.of(input));
    }

    @Test
    void readsBothCodecsFromARealResponse() {
        MuxInputCodecs codecs = MuxInputInfoReader.read(realResponse());

        assertEquals("h264", codecs.videoCodec());
        assertEquals("aac", codecs.audioCodec());
    }

    @Test
    void readsTheFieldNamedEncodingNotCodec() {
        // Hai cái bẫy đặt cạnh nhau: asset object gọi track là "tracks[]" và KHÔNG có codec;
        // input-info gọi là "file.tracks[]" và gọi trường là "encoding". Đọc nhầm sang "codec" ở đây
        // sẽ lại cho ra null lặng lẽ — đúng con đường đã đi một lần rồi.
        Map<String, Object> wrongFieldName = Map.of("data", List.of(Map.of(
                "file", Map.of("tracks", List.of(Map.of("type", "video", "codec", "h264"))))));

        assertNull(MuxInputInfoReader.read(wrongFieldName).videoCodec());
    }

    @Test
    void leavesAudioNullForASilentVideo() {
        // Screen recording không tiếng: không có track audio nào cả.
        Map<String, Object> silent = Map.of("data", List.of(Map.of(
                "file", Map.of("tracks", List.of(Map.of("type", "video", "encoding", "h264"))))));

        MuxInputCodecs codecs = MuxInputInfoReader.read(silent);

        assertEquals("h264", codecs.videoCodec());
        assertNull(codecs.audioCodec());
    }

    @Test
    void survivesEveryShapeOfMissingData() {
        // input-info có thể chưa sẵn sàng, hoặc trả về thứ ta không lường trước. Không được ném:
        // lời gọi này nằm trên đường READY của một video ĐÃ xem được.
        assertNull(MuxInputInfoReader.read(null).videoCodec());
        assertNull(MuxInputInfoReader.read(Map.of()).videoCodec());
        assertNull(MuxInputInfoReader.read(Map.of("data", List.of())).videoCodec());
        assertNull(MuxInputInfoReader.read(Map.of("data", List.of(Map.of()))).videoCodec());
        // data là object thay vì mảng — hình dạng của MỌI endpoint Mux khác, nên đây là nhầm lẫn
        // dễ xảy ra nhất nếu Mux đổi API.
        assertNull(MuxInputInfoReader.read(Map.of("data", Map.of("file", Map.of()))).videoCodec());
    }
}
