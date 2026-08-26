package xyz.hustlytasker.review.media;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.Test;
import xyz.hustlytasker.review.config.ReviewProperties;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "Vé xem" là thứ duy nhất đứng giữa một playbackId và toàn internet, nên nó được kiểm bằng cách
 * PARSE LẠI vé thật bằng public key — không phải bằng cách so chuỗi.
 *
 * <p>Nhóm test đầu chạy ở chế độ giả ({@code mock=true}, chưa có {@code MUX_SIGNING_*}) nên issuer tự
 * sinh một cặp RSA tạm; chữ ký vẫn là chữ ký RS256 thật, chỉ khác là Mux không biết public key đó.
 * Nhóm sau ({@code mock=false}) nạp key thật ở cả 4 hình dạng có thể gặp — xem khối chú thích giữa
 * file để biết vì sao nhóm đó phải tồn tại.
 */
class MuxPlaybackTokenIssuerTest {

    private static final Instant NOW = Instant.parse("2026-08-24T10:00:00Z");
    private static final String PLAYBACK_ID = "pbid_abc123";

    private MuxPlaybackTokenIssuer issuerAt(Instant now, int ttlMinutes) {
        ReviewProperties properties = new ReviewProperties();
        properties.setMock(true);
        properties.getMux().setPlaybackTokenTtlMinutes(ttlMinutes);
        return new MuxPlaybackTokenIssuer(properties, Clock.fixed(now, ZoneOffset.UTC));
    }

    private Jws<Claims> parse(MuxPlaybackTokenIssuer issuer, String token, Instant readingAt) {
        return Jwts.parser()
                .verifyWith(issuer.getPublicKey())
                .clock(() -> java.util.Date.from(readingAt))
                .build()
                .parseSignedClaims(token);
    }

    @Test
    void issuesATokenBoundToThePlaybackIdAndAudience() {
        MuxPlaybackTokenIssuer issuer = issuerAt(NOW, 120);

        Jws<Claims> parsed = parse(issuer, issuer.issue(PLAYBACK_ID, MuxPlaybackTokenIssuer.Audience.VIDEO), NOW);

        assertEquals(PLAYBACK_ID, parsed.getPayload().getSubject());
        assertTrue(parsed.getPayload().getAudience().contains("v"));
        assertEquals("RS256", parsed.getHeader().getAlgorithm());
        // kid phải có mặt: Mux dùng nó để biết dùng public key nào mà verify.
        assertEquals("fake-signing-key", parsed.getHeader().getKeyId());
    }

    @Test
    void videoAndThumbnailTicketsAreDifferentTickets() {
        // Mux không cho dùng vé video để lấy thumbnail. Nếu một ngày ai đó "tối ưu" bằng cách phát
        // một vé dùng chung, test này phải đỏ.
        MuxPlaybackTokenIssuer issuer = issuerAt(NOW, 120);

        String video = issuer.issue(PLAYBACK_ID, MuxPlaybackTokenIssuer.Audience.VIDEO);
        String thumbnail = issuer.issue(PLAYBACK_ID, MuxPlaybackTokenIssuer.Audience.THUMBNAIL);

        assertNotEquals(video, thumbnail);
        assertTrue(parse(issuer, thumbnail, NOW).getPayload().getAudience().contains("t"));
    }

    @Test
    void tokenExpiresAfterTheConfiguredTtl() {
        MuxPlaybackTokenIssuer issuer = issuerAt(NOW, 120);
        String token = issuer.issue(PLAYBACK_ID, MuxPlaybackTokenIssuer.Audience.VIDEO);

        // Còn hạn ở phút thứ 119...
        parse(issuer, token, NOW.plusSeconds(119 * 60));
        // ...và hết hạn ở phút thứ 121. Đây chính là "vé có hạn dùng" của luồng: hết hạn thì client
        // xin vé mới, không phải xin lại link.
        assertThrows(ExpiredJwtException.class, () -> parse(issuer, token, NOW.plusSeconds(121 * 60)));
    }

    @Test
    void aTicketForOneVideoDoesNotOpenAnother() {
        MuxPlaybackTokenIssuer issuer = issuerAt(NOW, 120);

        String token = issuer.issue(PLAYBACK_ID, MuxPlaybackTokenIssuer.Audience.VIDEO);

        // sub bị ràng vào đúng một playbackId — Mux từ chối nếu đem vé này mở video khác.
        assertNotEquals("pbid_khac", parse(issuer, token, NOW).getPayload().getSubject());
    }

    @Test
    void failsFastWhenSigningKeyIsMissingAndMockIsOff() {
        ReviewProperties properties = new ReviewProperties();
        properties.setMock(false);

        // Không có key thật mà cũng không ở chế độ giả ⇒ phải chết lúc dựng bean, kèm tên biến còn
        // trống. Trạng thái "chạy được nhưng không phát nổi vé" là thứ ta cố ý không cho tồn tại.
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> new MuxPlaybackTokenIssuer(properties, Clock.fixed(NOW, ZoneOffset.UTC)));
        assertTrue(error.getMessage().contains("MUX_SIGNING_KEY_ID"));
    }

    // ---------------------------------------------------------------------------------------
    // Key THẬT: 4 tổ hợp (PKCS#1 / PKCS#8) × (PEM trần / base64 của PEM)
    //
    // Vì sao có nhóm test này: cho tới 2026-08-25, cả 5 test ở trên đều chạy ở chế độ giả, nơi key
    // do KeyPairGenerator sinh ra thẳng trong bộ nhớ — nghĩa là parsePrivateKey() CHƯA TỪNG được
    // gọi bởi bất kỳ test nào. Lần đầu chạy REVIEW_MOCK=false với signing key thật của Mux, app
    // chết lúc boot: dashboard Mux phát PKCS#1 ("BEGIN RSA PRIVATE KEY") còn code chỉ nhận PKCS#8.
    // Suite 340 test xanh không nói được gì về điều đó. Đây là các test nói được.
    // ---------------------------------------------------------------------------------------

    private MuxPlaybackTokenIssuer issuerWithRealKey(String configuredKey) {
        ReviewProperties properties = new ReviewProperties();
        properties.setMock(false); // buộc đi đường key thật, không có đường lùi sinh key tạm
        properties.getMux().setSigningKeyId("kid-that");
        properties.getMux().setSigningPrivateKey(configuredKey);
        return new MuxPlaybackTokenIssuer(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    /** Vé phải verify được bằng ĐÚNG public key của cặp khoá gốc — chứng minh parse ra đúng key đó. */
    private void assertIssuesTicketVerifiableBy(MuxPlaybackTokenIssuer issuer, PublicKey publicKey) {
        Jws<Claims> parsed = Jwts.parser()
                .verifyWith(publicKey)
                .clock(() -> java.util.Date.from(NOW))
                .build()
                .parseSignedClaims(issuer.issue(PLAYBACK_ID, MuxPlaybackTokenIssuer.Audience.VIDEO));

        assertEquals(PLAYBACK_ID, parsed.getPayload().getSubject());
        assertEquals("kid-that", parsed.getHeader().getKeyId());
    }

    @Test
    void readsPkcs1PemTheWayMuxActuallyIssuesIt() {
        KeyPair pair = newRsaKeyPair();

        assertIssuesTicketVerifiableBy(issuerWithRealKey(pkcs1Pem(pair)), pair.getPublic());
    }

    @Test
    void readsPkcs1PemWrappedInBase64TheWayItSitsInEnv() {
        // Đây chính xác là hình dạng của MUX_SIGNING_PRIVATE_KEY trong .env: base64 của PEM PKCS#1.
        KeyPair pair = newRsaKeyPair();
        String base64OfPem = Base64.getEncoder().encodeToString(pkcs1Pem(pair).getBytes(java.nio.charset.StandardCharsets.UTF_8));

        assertIssuesTicketVerifiableBy(issuerWithRealKey(base64OfPem), pair.getPublic());
    }

    @Test
    void stillReadsPkcs8Pem() {
        // Dạng cũ phải tiếp tục chạy: thêm PKCS#1 là mở rộng, không phải thay thế.
        KeyPair pair = newRsaKeyPair();

        assertIssuesTicketVerifiableBy(issuerWithRealKey(pkcs8Pem(pair)), pair.getPublic());
    }

    @Test
    void stillReadsPkcs8PemWrappedInBase64() {
        KeyPair pair = newRsaKeyPair();
        String base64OfPem = Base64.getEncoder().encodeToString(pkcs8Pem(pair).getBytes(java.nio.charset.StandardCharsets.UTF_8));

        assertIssuesTicketVerifiableBy(issuerWithRealKey(base64OfPem), pair.getPublic());
    }

    @Test
    void rejectsAKeyThatIsNotAKey() {
        String junk = Base64.getEncoder().encodeToString(
                "-----BEGIN RSA PRIVATE KEY-----\nZm9vYmFy\n-----END RSA PRIVATE KEY-----"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> issuerWithRealKey(junk));
        assertTrue(error.getMessage().contains("MUX_SIGNING_PRIVATE_KEY"));
        // Thông báo lỗi KHÔNG được chứa nội dung key — đây là private key.
        assertTrue(!error.getMessage().contains("BEGIN"));
    }

    private static KeyPair newRsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pkcs8Pem(KeyPair pair) {
        return pem("PRIVATE KEY", pair.getPrivate().getEncoded());
    }

    /**
     * JDK chỉ xuất được PKCS#8, nên PKCS#1 ở đây được lấy ra bằng cách bóc đúng cái vỏ mà production
     * code phải bọc vào: {@code PrivateKeyInfo} = SEQUENCE { INTEGER, SEQUENCE, OCTET STRING }, và
     * ruột của OCTET STRING chính là DER của PKCS#1. Không hardcode key nào vào repo.
     */
    private static String pkcs1Pem(KeyPair pair) {
        byte[] pkcs8 = pair.getPrivate().getEncoded();
        DerCursor cursor = new DerCursor(pkcs8);
        cursor.enterSequence();
        cursor.skipField(); // version
        cursor.skipField(); // AlgorithmIdentifier
        return pem("RSA PRIVATE KEY", cursor.readFieldContent()); // privateKey OCTET STRING
    }

    private static String pem(String label, byte[] der) {
        String body = Base64.getMimeEncoder(64, "\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .encodeToString(der);
        return "-----BEGIN " + label + "-----\n" + body + "\n-----END " + label + "-----";
    }

    /** Đọc DER vừa đủ cho việc bóc vỏ ở trên — không phải parser đầy đủ. */
    private static final class DerCursor {
        private final byte[] bytes;
        private int at;

        private DerCursor(byte[] bytes) {
            this.bytes = bytes;
        }

        private void enterSequence() {
            at++;          // tag
            readLength();  // bước vào trong, không nhảy qua nội dung
        }

        private void skipField() {
            at++;
            // KHÔNG viết `at += readLength()`: Java nạp giá trị `at` cũ TRƯỚC khi gọi hàm, nên
            // phần con trỏ mà readLength() vừa đẩy qua các byte độ dài sẽ bị ghi đè mất.
            int length = readLength();
            at += length;
        }

        private byte[] readFieldContent() {
            at++;
            int length = readLength();
            byte[] content = new byte[length];
            System.arraycopy(bytes, at, content, 0, length);
            at += length;
            return content;
        }

        private int readLength() {
            int first = bytes[at++] & 0xFF;
            if (first < 0x80) {
                return first;
            }
            int length = 0;
            for (int i = 0; i < (first & 0x7F); i++) {
                length = (length << 8) | (bytes[at++] & 0xFF);
            }
            return length;
        }
    }
}
