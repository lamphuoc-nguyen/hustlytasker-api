package xyz.hustlytasker.review.media;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import xyz.hustlytasker.review.config.ReviewProperties;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Bản thật, gọi REST API của Mux. Không dùng SDK — Mux chỉ có 3 lời gọi trong toàn bộ F06, và dự án
 * đã có sẵn khuôn {@code RestClient} từ {@code EmailServiceImpl} (Resend).
 *
 * <p>Fail-fast giống {@code R2StorageImpl}: thiếu credential thì ném ngay ở constructor, kèm tên biến
 * môi trường còn trống. Đặt {@code app.review.mock=true} để chạy bằng {@link FakeMuxService}.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.review.mock", havingValue = "false", matchIfMissing = true)
public class MuxServiceImpl implements MuxService {

    private static final String MUX_API_BASE_URL = "https://api.mux.com";

    private final RestClient restClient;

    @Autowired
    public MuxServiceImpl(ReviewProperties properties) {
        this(properties, RestClient.builder());
    }

    /**
     * BG3 (BG-3): nhận {@code RestClient.Builder} để test bind được {@code MockRestServiceServer} và khẳng định BODY gửi
     * Mux — bài học Paddle 2026-09-10: stub xanh không chứng minh được thứ đi ra ngoài dây. Prod đi qua constructor trên.
     */
    MuxServiceImpl(ReviewProperties properties, RestClient.Builder restClientBuilder) {
        ReviewProperties.Mux mux = properties.getMux();
        requireConfigured("MUX_TOKEN_ID", mux.getTokenId());
        requireConfigured("MUX_TOKEN_SECRET", mux.getTokenSecret());

        String basic = Base64.getEncoder().encodeToString(
                (mux.getTokenId() + ":" + mux.getTokenSecret()).getBytes(StandardCharsets.UTF_8));
        this.restClient = restClientBuilder
                .baseUrl(MUX_API_BASE_URL)
                .defaultHeader("Authorization", "Basic " + basic)
                .build();
        log.info("F06 MuxService: dùng Mux Video API thật tại {}", MUX_API_BASE_URL);
    }

    private static void requireConfigured(String envName, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "F06: biến môi trường " + envName + " đang trống nhưng app.review.mock=false. "
                            + "Điền credential R2/Mux, hoặc đặt REVIEW_MOCK=true để chạy bằng adapter giả.");
        }
    }

    @Override
    public String createAssetFromUrl(String inputUrl, String passthrough, MuxEncodeProfile profile) {
        // playback_policies=["signed"]: KHÔNG đổi thành "public". Với public, bất kỳ ai có được
        // playbackId (nó nằm trong mọi URL video) đều xem/tải thoải mái, và ta mất hoàn toàn khả năng
        // kiểm soát ai xem được gì — kể cả sau khi thu hồi link chia sẻ.
        //
        // Tên trường: API hiện tại của Mux dùng "inputs"/"playback_policies" (số nhiều). Bản Next.js
        // cũ dùng "input"/"playback_policy" (số ít, đã deprecated) — đừng chép ngược lại từ diagram.
        //
        // BG3 (2026-09-15): hai nút chi phí đi theo gói — xem MuxEncodeProfile. max_resolution_tier LUÔN gửi tường minh,
        // kể cả 1080p, để hoá đơn không đổi theo mặc định ngầm của Mux.
        Map<String, Object> body = Map.of(
                "inputs", List.of(Map.of("url", inputUrl)),
                "playback_policies", List.of("signed"),
                "video_quality", profile.videoQuality(),
                "max_resolution_tier", profile.maxResolutionTier(),
                "passthrough", passthrough);

        Map<?, ?> response = restClient.post()
                .uri("/video/v1/assets")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(Map.class);

        String assetId = MuxAssetPayloadReader.read(data(response)).assetId();
        if (assetId == null) {
            throw new IllegalStateException("F06: Mux tạo asset xong nhưng không trả về id (passthrough=" + passthrough + ")");
        }
        return assetId;
    }

    @Override
    public MuxAssetInfo getAsset(String muxAssetId) {
        Map<?, ?> response = restClient.get()
                .uri("/video/v1/assets/{assetId}", muxAssetId)
                .retrieve()
                .body(Map.class);
        return MuxAssetPayloadReader.read(data(response));
    }

    @Override
    public MuxInputCodecs getInputCodecs(String muxAssetId) {
        try {
            Map<?, ?> response = restClient.get()
                    .uri("/video/v1/assets/{assetId}/input-info", muxAssetId)
                    .retrieve()
                    .body(Map.class);
            return MuxInputInfoReader.read(response);
        } catch (RuntimeException e) {
            // CỐ Ý nuốt: xem javadoc của MuxService#getInputCodecs. Video đã READY và xem được;
            // hai cột codec null là cái giá rẻ hơn nhiều so với việc chặn READY hay làm Mux retry.
            log.warn("F06: không đọc được input-info của asset {} ({}) — bỏ trống codec",
                    muxAssetId, e.getClass().getSimpleName());
            return MuxInputCodecs.UNKNOWN;
        }
    }

    @Override
    public void deleteAsset(String muxAssetId) {
        try {
            restClient.delete()
                    .uri("/video/v1/assets/{assetId}", muxAssetId)
                    .retrieve()
                    .toBodilessEntity();
        } catch (HttpClientErrorException.NotFound e) {
            // 404 = asset không còn ở đó nữa, tức đúng trạng thái ta muốn. Phải nuốt: lời gọi này chạy
            // SAU commit (D9.1) nên một lượt chạy lại sẽ gặp chính 404 này, và biến nó thành lỗi sẽ đánh
            // dấu orphanedFromPurge cho một asset thực ra đã sạch. Xem hợp đồng ở {@code MuxService}.
            log.debug("F16 purge: asset Mux {} đã không còn, coi như đã xoá", muxAssetId);
        }
    }

    /** Mọi response của Mux bọc payload trong khoá {@code data}. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(Map<?, ?> response) {
        if (response == null || !(response.get("data") instanceof Map<?, ?> data)) {
            return Map.of();
        }
        return (Map<String, Object>) data;
    }
}
