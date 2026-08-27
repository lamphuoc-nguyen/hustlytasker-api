package xyz.hustlytasker.review.media;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.review.config.ReviewProperties;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit test thuần (không Spring, không Docker) cho lớp bảo vệ duy nhất của endpoint webhook.
 *
 * <p>Endpoint {@code /api/v1/webhooks/mux} là {@code permitAll} — bất kỳ ai trên internet cũng POST
 * vào được. Thứ duy nhất ngăn một người lạ tự tuyên bố "video X đã sẵn sàng" là chữ ký ở đây, nên
 * mỗi nhánh từ chối bên dưới là một lỗ hổng nếu nó biến mất.
 */
class MuxSignatureVerifierTest {

    private static final String SECRET = "test-webhook-secret";
    private static final Instant NOW = Instant.parse("2026-08-24T10:00:00Z");
    private static final String BODY = "{\"id\":\"evt_1\",\"type\":\"video.asset.ready\"}";

    private MuxSignatureVerifier verifierAt(Instant now, String secret) {
        ReviewProperties properties = new ReviewProperties();
        properties.getMux().setWebhookSecret(secret);
        properties.getMux().setWebhookToleranceSeconds(300);
        return new MuxSignatureVerifier(properties, Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void acceptsASignatureItProducedItself() {
        MuxSignatureVerifier verifier = verifierAt(NOW, SECRET);
        String header = verifier.sign(BODY, NOW.getEpochSecond());

        assertTrue(verifier.isValid(BODY, header));
    }

    @Test
    void rejectsWhenBodyChangedByASingleByte() {
        MuxSignatureVerifier verifier = verifierAt(NOW, SECRET);
        String header = verifier.sign(BODY, NOW.getEpochSecond());

        // Đây là kịch bản thật: kẻ tấn công bắt được một webhook hợp lệ rồi sửa assetId trong đó.
        assertFalse(verifier.isValid(BODY.replace("evt_1", "evt_2"), header));
    }

    @Test
    void rejectsWhenSignedWithADifferentSecret() {
        String header = verifierAt(NOW, "attacker-secret").sign(BODY, NOW.getEpochSecond());

        assertFalse(verifierAt(NOW, SECRET).isValid(BODY, header));
    }

    @Test
    void rejectsAReplayOlderThanTheTolerance() {
        // Chữ ký vẫn ĐÚNG — chỉ có timestamp là cũ. Đây chính là lý do cửa sổ thời gian tồn tại:
        // không có nó, một request bắt được hôm nay dùng lại được mãi mãi.
        MuxSignatureVerifier signer = verifierAt(NOW.minusSeconds(600), SECRET);
        String header = signer.sign(BODY, NOW.minusSeconds(600).getEpochSecond());

        assertFalse(verifierAt(NOW, SECRET).isValid(BODY, header));
    }

    @Test
    void acceptsASignatureFromTheFutureWithinTolerance() {
        // Đồng hồ hai bên lệch vài chục giây là bình thường; lệch về phía tương lai cũng phải chấp
        // nhận, nếu không webhook sẽ rớt ngẫu nhiên khi máy chủ chạy chậm hơn Mux.
        long future = NOW.plusSeconds(120).getEpochSecond();
        String header = verifierAt(NOW, SECRET).sign(BODY, future);

        assertTrue(verifierAt(NOW, SECRET).isValid(BODY, header));
    }

    @Test
    void rejectsEverythingWhenSecretIsNotConfigured() {
        // Cấu hình thiếu KHÔNG được biến webhook thành cửa mở. Nếu một ngày ai đó "sửa cho tiện" để
        // secret rỗng nghĩa là bỏ qua kiểm tra, test này phải đỏ.
        MuxSignatureVerifier unconfigured = verifierAt(NOW, "");

        assertFalse(unconfigured.isValid(BODY, "t=" + NOW.getEpochSecond() + ",v1=deadbeef"));
    }

    @Test
    void rejectsMalformedOrMissingHeaders() {
        MuxSignatureVerifier verifier = verifierAt(NOW, SECRET);

        assertFalse(verifier.isValid(BODY, null));
        assertFalse(verifier.isValid(BODY, ""));
        assertFalse(verifier.isValid(BODY, "v1=abc"));                       // thiếu t=
        assertFalse(verifier.isValid(BODY, "t=" + NOW.getEpochSecond()));    // thiếu v1=
        assertFalse(verifier.isValid(BODY, "t=không-phải-số,v1=abc"));
    }
}
