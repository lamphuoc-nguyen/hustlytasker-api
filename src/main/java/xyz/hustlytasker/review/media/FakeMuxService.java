package xyz.hustlytasker.review.media;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Mux giả. Bật bằng {@code app.review.mock=true} (mặc định ở profile {@code local}, tức toàn bộ test).
 *
 * <p><b>Cố ý KHÔNG tự bắn webhook "ready".</b> Đã cân nhắc và loại: nếu adapter giả tự đẩy sự kiện
 * ready vào trong, thì (a) đường webhook thật — verify chữ ký, ghi sổ {@code WebhookEvent}, chống xử
 * lý trùng — sẽ không bao giờ được chạy trong test, và (b) test nào tự gửi webhook sẽ đua với cú bắn
 * ngầm này và trở nên chập chờn. Thay vào đó, test tự dựng payload bằng {@link #readyWebhookPayload}
 * rồi POST vào đúng endpoint thật, ký bằng {@code MuxSignatureVerifier.sign}.
 *
 * <p>Hệ quả cần biết khi chạy tay ở local: version VIDEO sẽ nằm ở {@code PROCESSING} cho tới khi bạn
 * tự gửi webhook. Đó là trạng thái đúng — không có Mux thật thì không có gì nén xong cả.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.review.mock", havingValue = "true")
public class FakeMuxService implements MuxService {

    private final Map<String, CreatedAsset> assets = new ConcurrentHashMap<>();
    /** assetId -> lý do lỗi. Đặt bởi {@link #markErrored} để test được đường đối chiếu của janitor F3. */
    private final Map<String, String> erroredAssets = new ConcurrentHashMap<>();
    /** assetId mà Mux còn đang nén. Đặt bởi {@link #markPreparing}; mặc định fake coi mọi asset là ready. */
    private final java.util.Set<String> preparingAssets = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final AtomicLong assetSequence = new AtomicLong();
    /**
     * N68: id phải duy nhất giữa các INSTANCE, không chỉ trong một instance — {@code ReviewVersion.muxAssetId} là unique. Test
     * dùng chung DB giữa nhiều Spring context (mỗi context một fake, bộ đếm cùng bắt đầu từ 1), và local dev khởi động lại app
     * trên DB cũ cũng đếm lại từ 1.
     */
    private final String instanceTag = java.util.UUID.randomUUID().toString().substring(0, 8);

    public FakeMuxService() {
        log.warn("F06: đang chạy FakeMuxService (app.review.mock=true) — không có video nào lên Mux thật.");
    }

    @Override
    public String createAssetFromUrl(String inputUrl, String passthrough, MuxEncodeProfile profile) {
        long index = assetSequence.incrementAndGet();
        String assetId = "fake-asset-" + instanceTag + "-" + index;
        assets.put(assetId, new CreatedAsset(assetId, "fake-playback-" + instanceTag + "-" + index, inputUrl, passthrough, profile));
        return assetId;
    }

    /** Tiện cho test chỉ cần một asset tồn tại (janitor F3, purge) — profile {@link MuxEncodeProfile#DEFAULT}. */
    public String createAssetFromUrl(String inputUrl, String passthrough) {
        return createAssetFromUrl(inputUrl, passthrough, MuxEncodeProfile.DEFAULT);
    }

    @Override
    public MuxAssetInfo getAsset(String muxAssetId) {
        CreatedAsset asset = assets.get(muxAssetId);
        if (asset == null) {
            return new MuxAssetInfo(null, null, null, null, null, null, null, null, null);
        }
        return MuxAssetPayloadReader.read(assetObject(asset));
    }

    /**
     * Trả về đúng hình dạng {@code input-info} thật của Mux — codec nằm ở endpoint riêng, KHÔNG
     * nằm trong asset object. Xem {@link MuxInputCodecs}.
     */
    @Override
    public MuxInputCodecs getInputCodecs(String muxAssetId) {
        return assets.containsKey(muxAssetId)
                ? new MuxInputCodecs("h264", "aac")
                : MuxInputCodecs.UNKNOWN;
    }

    /**
     * Idempotent đúng như hợp đồng {@code MuxService#deleteAsset}: xoá asset không tồn tại là no-op.
     * {@link #hasAsset(String)} là thứ test dùng để chứng minh dry-run KHÔNG đụng tới Mux (D9.4).
     */
    @Override
    public void deleteAsset(String muxAssetId) {
        assets.remove(muxAssetId);
        erroredAssets.remove(muxAssetId);
        preparingAssets.remove(muxAssetId);
    }

    // ---- API test-only ---------------------------------------------------------------------------

    /** F16 D9.4 — "asset này còn trên Mux không": câu hỏi mà test dry-run phải trả lời được. */
    public boolean hasAsset(String muxAssetId) {
        return assets.containsKey(muxAssetId);
    }

    public CreatedAsset requireAsset(String muxAssetId) {
        CreatedAsset asset = assets.get(muxAssetId);
        if (asset == null) {
            throw new IllegalArgumentException("FakeMuxService: chưa từng tạo asset " + muxAssetId);
        }
        return asset;
    }

    /** Payload y hệt hình dạng webhook thật của Mux, để test POST vào endpoint thật. */
    public Map<String, Object> readyWebhookPayload(String eventId, String muxAssetId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", eventId);
        payload.put("type", "video.asset.ready");
        payload.put("data", assetObject(requireAsset(muxAssetId)));
        return payload;
    }

    public Map<String, Object> erroredWebhookPayload(String eventId, String muxAssetId, String message) {
        Map<String, Object> asset = assetObject(requireAsset(muxAssetId));
        asset.put("status", "errored");
        asset.put("errors", Map.of("type", "invalid_input", "messages", List.of(message)));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", eventId);
        payload.put("type", "video.asset.errored");
        payload.put("data", asset);
        return payload;
    }

    public void reset() {
        assets.clear();
        erroredAssets.clear();
        preparingAssets.clear();
    }

    /**
     * Giả lập "Mux vẫn đang nén" — trạng thái mà janitor F3 phải để yên chứ không được đánh FAILED.
     * Mặc định fake coi mọi asset là ready ngay, nên không có method này thì không test được nhánh đó.
     */
    public void markPreparing(String muxAssetId) {
        requireAsset(muxAssetId);
        preparingAssets.add(muxAssetId);
    }

    /**
     * Giả lập "Mux đã đánh hỏng asset này" mà KHÔNG gửi webhook — đúng tình huống janitor F3 sinh ra
     * để xử lý: sự kiện errored bị mất trên đường, và cách duy nhất biết được là tự đi hỏi.
     */
    public void markErrored(String muxAssetId, String message) {
        requireAsset(muxAssetId);
        erroredAssets.put(muxAssetId, message);
    }

    private Map<String, Object> assetObject(CreatedAsset asset) {
        String erroredReason = erroredAssets.get(asset.assetId());
        Map<String, Object> videoTrack = new LinkedHashMap<>();
        videoTrack.put("type", "video");
        videoTrack.put("max_width", 1920);
        videoTrack.put("max_height", 1080);
        videoTrack.put("max_frame_rate", 29.97);

        Map<String, Object> audioTrack = new LinkedHashMap<>();
        audioTrack.put("type", "audio");

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", asset.assetId());
        data.put("status", status(asset.assetId(), erroredReason));
        if (erroredReason != null) {
            data.put("errors", Map.of("type", "invalid_input", "messages", List.of(erroredReason)));
        }
        data.put("duration", 12.5);
        data.put("passthrough", asset.passthrough());
        data.put("playback_ids", List.of(Map.of("id", asset.playbackId(), "policy", "signed")));
        data.put("tracks", List.of(videoTrack, audioTrack));
        return data;
    }

    private String status(String assetId, String erroredReason) {
        if (erroredReason != null) {
            return "errored";
        }
        return preparingAssets.contains(assetId) ? "preparing" : "ready";
    }

    /** BG3: {@code profile} là thứ test khẳng định — fake ghi lại đúng cái đã "gửi Mux". */
    public record CreatedAsset(String assetId, String playbackId, String inputUrl, String passthrough,
                               MuxEncodeProfile profile) {}
}
