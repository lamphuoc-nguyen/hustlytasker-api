package xyz.hustlytasker.review.media;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Phần duy nhất của tích hợp Mux unit-test được: đọc "asset object" thành metadata.
 *
 * <p>Payload dựng tay theo đúng hình dạng Mux trả về. Điều đáng kiểm nhất không phải đường hạnh
 * phúc mà là đường THIẾU TRƯỜNG: webhook đến từ bên ngoài, và một trường vắng mặt không được phép
 * biến thành exception làm Mux retry vô hạn.
 *
 * <p><b>Cảnh báo đã phải trả giá một lần:</b> "dựng tay theo đúng hình dạng Mux trả về" chỉ đúng khi
 * ai đó đã thật sự nhìn vào một response thật. Bản đầu của file này nhét {@code codec} vào track và
 * assert đọc ra {@code "h264"}/{@code "aac"} — Mux <b>không hề</b> có trường đó (kiểm 2026-08-25
 * trên hai asset thật), nên test xanh trong khi production luôn ghi null. Track object dưới đây giờ
 * chép đúng những khoá Mux thật trả về, không thừa một khoá nào.
 */
class MuxAssetPayloadReaderTest {

    private Map<String, Object> readyAsset() {
        Map<String, Object> videoTrack = new LinkedHashMap<>();
        videoTrack.put("type", "video");
        videoTrack.put("max_width", 1920);
        videoTrack.put("max_height", 1080);
        videoTrack.put("max_frame_rate", 29.97);
        videoTrack.put("duration", 12.4);

        Map<String, Object> audioTrack = new LinkedHashMap<>();
        audioTrack.put("type", "audio");
        audioTrack.put("max_channels", 2);

        Map<String, Object> asset = new LinkedHashMap<>();
        asset.put("id", "asset_123");
        asset.put("duration", 12.5);
        asset.put("playback_ids", List.of(Map.of("id", "pbid_signed", "policy", "signed")));
        asset.put("tracks", List.of(videoTrack, audioTrack));
        return asset;
    }

    @Test
    void readsEveryFieldFromAReadyAsset() {
        MuxAssetInfo info = MuxAssetPayloadReader.read(readyAsset());

        assertEquals("asset_123", info.assetId());
        assertEquals("pbid_signed", info.playbackId());
        assertEquals(12500, info.durationMs());
        assertEquals(1920, info.width());
        assertEquals(1080, info.height());
    }

    @Test
    void convertsDecimalFrameRateIntoAnExactFraction() {
        // 29.97 fps: cột trong DB là phân số nguyên. Quy ước là nhân 1000 rồi rút gọn, nên phải ra
        // 2997/100 — đúng bằng con số Mux báo. KHÔNG phải 30000/1001: đó là suy diễn về ý định của
        // nguồn, không phải số đo, và F06 không có căn cứ nào để suy diễn như vậy.
        MuxAssetInfo info = MuxAssetPayloadReader.read(readyAsset());

        assertEquals(2997, info.fpsNumerator());
        assertEquals(100, info.fpsDenominator());
        assertEquals(29.97, info.fpsNumerator().doubleValue() / info.fpsDenominator(), 0.0001);
    }

    @Test
    void reducesWholeNumberFrameRates() {
        Map<String, Object> asset = readyAsset();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tracks = (List<Map<String, Object>>) asset.get("tracks");
        tracks.get(0).put("max_frame_rate", 30.0);

        MuxAssetInfo info = MuxAssetPayloadReader.read(asset);

        assertEquals(30, info.fpsNumerator());
        assertEquals(1, info.fpsDenominator());
    }

    @Test
    void prefersTheSignedPlaybackIdWhenSeveralExist() {
        Map<String, Object> asset = readyAsset();
        asset.put("playback_ids", List.of(
                Map.of("id", "pbid_public", "policy", "public"),
                Map.of("id", "pbid_signed", "policy", "signed")));

        // F06 luôn tạo asset với policy signed. Nếu vì lý do nào đó asset có cả hai, lấy nhầm cái
        // public nghĩa là phát ra một id xem được mà không cần vé.
        assertEquals("pbid_signed", MuxAssetPayloadReader.read(asset).playbackId());
    }

    @Test
    void survivesAPayloadWithNothingInIt() {
        MuxAssetInfo empty = MuxAssetPayloadReader.read(Map.of());

        assertNull(empty.assetId());
        assertNull(empty.playbackId());
        assertNull(empty.durationMs());
        assertNull(empty.width());
        assertNull(empty.fpsNumerator());
    }

    @Test
    void survivesANullPayload() {
        assertNull(MuxAssetPayloadReader.read(null).assetId());
    }

    @Test
    void readsAnAssetWithNoAudioTrackAtAll() {
        // Video câm là chuyện bình thường (screen recording không tiếng chẳng hạn). Thiếu hẳn track
        // audio không được làm hỏng phần còn lại.
        Map<String, Object> asset = readyAsset();
        asset.put("tracks", List.of(Map.of("type", "video", "max_width", 1280, "max_height", 720)));

        MuxAssetInfo info = MuxAssetPayloadReader.read(asset);

        assertEquals(1280, info.width());
        assertEquals(720, info.height());
    }
}
