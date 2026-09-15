package xyz.hustlytasker.review.media;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import xyz.hustlytasker.review.config.ReviewProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * BG3 (BG-3) — khẳng định BODY thật đi ra dây tới Mux, không phải fake. Trước 2026-09-15 {@code MuxServiceImpl} tự dựng
 * {@code RestClient} nên không có test nào nhìn thấy body; bài học Paddle (2026-09-10): bốn lỗi mà stub xanh không bắt được.
 */
class MuxServiceImplRequestTest {

    private MockRestServiceServer server;
    private MuxServiceImpl service;

    @BeforeEach
    void setUp() {
        ReviewProperties properties = new ReviewProperties();
        properties.getMux().setTokenId("token-id");
        properties.getMux().setTokenSecret("token-secret");
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        service = new MuxServiceImpl(properties, builder);
    }

    @Test
    void scaleAssetAsksMuxForTheFourKTierWithBasicEncoding() {
        server.expect(requestTo("https://api.mux.com/video/v1/assets"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Basic dG9rZW4taWQ6dG9rZW4tc2VjcmV0"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.inputs[0].url").value("https://r2.example/v1"))
                .andExpect(jsonPath("$.playback_policies[0]").value("signed"))
                .andExpect(jsonPath("$.passthrough").value("v1"))
                .andExpect(jsonPath("$.video_quality").value("basic"))
                .andExpect(jsonPath("$.max_resolution_tier").value("2160p"))
                .andRespond(withSuccess("{\"data\":{\"id\":\"asset-4k\"}}", MediaType.APPLICATION_JSON));

        String assetId = service.createAssetFromUrl("https://r2.example/v1", "v1", MuxEncodeProfile.UHD_4K);

        assertEquals("asset-4k", assetId);
        server.verify();
    }

    @Test
    void defaultProfilePinsTheTenEightyTierExplicitly() {
        // Không dựa vào mặc định ngầm của Mux ("1080p khi bỏ trống") — nếu Mux đổi mặc định, hoá đơn đổi theo mà không ai thấy.
        server.expect(requestTo("https://api.mux.com/video/v1/assets"))
                .andExpect(jsonPath("$.video_quality").value("basic"))
                .andExpect(jsonPath("$.max_resolution_tier").value("1080p"))
                .andRespond(withSuccess("{\"data\":{\"id\":\"asset-hd\"}}", MediaType.APPLICATION_JSON));

        assertEquals("asset-hd", service.createAssetFromUrl("https://r2.example/v2", "v2", MuxEncodeProfile.DEFAULT));
        server.verify();
    }
}
