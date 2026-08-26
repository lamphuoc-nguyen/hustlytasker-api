package xyz.hustlytasker.review.media;

import io.jsonwebtoken.Jwts;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.config.ReviewProperties;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/**
 * Phát "vé xem" cho một video trên Mux — bước cuối cùng của luồng F06.
 *
 * <p><b>Vì sao cần vé:</b> asset được tạo với playback policy {@code signed}, nên bản thân
 * {@code playbackId} không đủ để xem. Mỗi lượt phát, trình duyệt phải kèm một JWT ngắn hạn do ta ký
 * bằng private key của signing key trên Mux. Không có cơ chế này thì ai cầm được URL video cũng
 * xem/tải thoải mái, kể cả sau khi link chia sẻ đã bị thu hồi.
 *
 * <p>Vé có 3 khán giả ({@code aud}) khác nhau và Mux phân biệt chúng: {@code v} cho video,
 * {@code t} cho thumbnail, {@code s} cho storyboard. Một vé {@code v} không mở được thumbnail.
 *
 * <p><b>Chế độ giả:</b> khi {@code app.review.mock=true} và chưa có key thật, class này tự sinh một
 * cặp RSA tạm trong bộ nhớ lúc khởi động. Chủ ý: không nhét key mẫu nào vào repo (một private key đã
 * commit là một private key đã lộ), mà test vẫn verify được chữ ký thật qua {@link #getPublicKey()}.
 * Khi {@code mock=false} thì thiếu key là fail lúc boot, không có đường lùi im lặng.
 */
@Slf4j
@Component
public class MuxPlaybackTokenIssuer {

    /** Khán giả của vé, theo đúng quy ước của Mux. */
    public enum Audience {
        VIDEO("v"),
        THUMBNAIL("t"),
        STORYBOARD("s");

        private final String claim;

        Audience(String claim) {
            this.claim = claim;
        }

        public String claim() {
            return claim;
        }
    }

    private final PrivateKey privateKey;

    /** Chỉ khác null ở chế độ giả — test dùng nó để verify vé mà không cần key thật. */
    @Getter
    private final PublicKey publicKey;

    private final String signingKeyId;
    private final Duration tokenTtl;
    private final Clock clock;

    public MuxPlaybackTokenIssuer(ReviewProperties properties, Clock clock) {
        ReviewProperties.Mux mux = properties.getMux();
        this.clock = clock;
        this.tokenTtl = Duration.ofMinutes(mux.getPlaybackTokenTtlMinutes());

        boolean hasRealKey = !mux.getSigningPrivateKey().isBlank() && !mux.getSigningKeyId().isBlank();
        if (hasRealKey) {
            this.privateKey = parsePrivateKey(mux.getSigningPrivateKey());
            this.publicKey = null;
            this.signingKeyId = mux.getSigningKeyId();
            log.info("F06 MuxPlaybackTokenIssuer: ký vé bằng signing key thật (kid={})", signingKeyId);
        } else if (properties.isMock()) {
            KeyPair ephemeral = generateEphemeralKeyPair();
            this.privateKey = ephemeral.getPrivate();
            this.publicKey = ephemeral.getPublic();
            this.signingKeyId = "fake-signing-key";
            log.warn("F06 MuxPlaybackTokenIssuer: app.review.mock=true và chưa có MUX_SIGNING_* — "
                    + "đang ký vé bằng cặp RSA tạm sinh trong bộ nhớ. Mux thật sẽ KHÔNG chấp nhận vé này.");
        } else {
            throw new IllegalStateException(
                    "F06: MUX_SIGNING_KEY_ID / MUX_SIGNING_PRIVATE_KEY đang trống nhưng app.review.mock=false. "
                            + "Điền credential R2/Mux, hoặc đặt REVIEW_MOCK=true để chạy bằng adapter giả.");
        }
    }

    /** Vé cho đúng một playbackId, đúng một loại khán giả, hết hạn sau {@code playback-token-ttl-minutes}. */
    public String issue(String playbackId, Audience audience) {
        Instant now = Instant.now(clock);
        return Jwts.builder()
                .header().keyId(signingKeyId).and()
                .subject(playbackId)
                .audience().single(audience.claim())
                .issuedAt(java.util.Date.from(now))
                .expiration(java.util.Date.from(now.plus(tokenTtl)))
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact();
    }

    public Instant expiresAt() {
        return Instant.now(clock).plus(tokenTtl);
    }

    /**
     * Mux phát signing key dưới dạng PEM đã bọc base64. Chấp nhận cả hai lớp bọc và cả hai định dạng
     * key bên trong:
     *
     * <ul>
     *   <li><b>Lớp ngoài</b>: chuỗi base64 của PEM (đúng thứ Mux đưa) hoặc PEM trần (khi ai đó dán
     *       thẳng vào {@code .env}).</li>
     *   <li><b>Bên trong</b>: {@code BEGIN RSA PRIVATE KEY} (<b>PKCS#1</b> — đây là thứ dashboard
     *       Mux thực sự phát ra) hoặc {@code BEGIN PRIVATE KEY} (<b>PKCS#8</b>).</li>
     * </ul>
     *
     * <p><b>Vì sao phải nhận PKCS#1:</b> JDK không có {@code KeySpec} cho nó — {@link KeyFactory}
     * chỉ hiểu PKCS#8 — nên bản đầu tiên của hàm này chỉ gọi {@link PKCS8EncodedKeySpec} và chết
     * ngay lúc boot với {@code algid parse error, not a sequence} khi gặp key thật của Mux (phát
     * hiện 2026-08-25, lần đầu chạy {@code REVIEW_MOCK=false}). Suite test không thể bắt được: ở
     * chế độ giả, key do {@code KeyPairGenerator} sinh ra và hàm này không hề được gọi. Cách chữa
     * không cần BouncyCastle là tự bọc DER của PKCS#1 vào vỏ {@code PrivateKeyInfo} (RFC 5208) rồi
     * đưa lại cho {@code KeyFactory}.
     */
    private static PrivateKey parsePrivateKey(String configured) {
        String pem = configured.trim();
        if (!pem.startsWith("-----BEGIN")) {
            pem = new String(Base64.getDecoder().decode(pem), StandardCharsets.UTF_8).trim();
        }
        boolean pkcs1 = pem.contains("BEGIN RSA PRIVATE KEY");
        String base64Body = pem
                .replaceAll("-----BEGIN [A-Z ]+-----", "")
                .replaceAll("-----END [A-Z ]+-----", "")
                .replaceAll("\\s", "");
        try {
            byte[] der = Base64.getDecoder().decode(base64Body);
            if (pkcs1) {
                der = wrapPkcs1AsPkcs8(der);
            }
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception e) {
            // KHÔNG log nội dung key trong thông báo lỗi.
            throw new IllegalStateException(
                    "F06: MUX_SIGNING_PRIVATE_KEY không đọc được (cần RSA PKCS#1 hoặc PKCS#8, "
                            + "dạng PEM hoặc base64 của PEM)", e);
        }
    }

    /**
     * Bọc DER của một {@code RSAPrivateKey} (PKCS#1) vào {@code PrivateKeyInfo} của PKCS#8:
     *
     * <pre>
     * SEQUENCE {
     *   INTEGER 0,                                     -- version
     *   SEQUENCE { OID 1.2.840.113549.1.1.1, NULL },   -- rsaEncryption
     *   OCTET STRING { DER của PKCS#1 }
     * }
     * </pre>
     *
     * <p>Không đụng tới ruột key — chỉ thêm đúng phần vỏ mà {@link KeyFactory} đòi.
     */
    private static byte[] wrapPkcs1AsPkcs8(byte[] pkcs1Der) {
        byte[] version = der(TAG_INTEGER, new byte[]{0});
        byte[] algorithmId = der(TAG_SEQUENCE, concat(RSA_ENCRYPTION_OID, NULL_PARAMETERS));
        byte[] privateKey = der(TAG_OCTET_STRING, pkcs1Der);
        return der(TAG_SEQUENCE, concat(version, algorithmId, privateKey));
    }

    private static final int TAG_INTEGER = 0x02;
    private static final int TAG_OCTET_STRING = 0x04;
    private static final int TAG_SEQUENCE = 0x30;

    /** OID 1.2.840.113549.1.1.1 (rsaEncryption), đã ở dạng TLV đầy đủ. */
    private static final byte[] RSA_ENCRYPTION_OID =
            {0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x01};

    /** NULL — AlgorithmIdentifier của rsaEncryption bắt buộc có tham số này, không được bỏ trống. */
    private static final byte[] NULL_PARAMETERS = {0x05, 0x00};

    /** Một TLV của DER: tag, độ dài (dạng ngắn hoặc dài), rồi nội dung. */
    private static byte[] der(int tag, byte[] content) {
        byte[] length = derLength(content.length);
        byte[] out = new byte[1 + length.length + content.length];
        out[0] = (byte) tag;
        System.arraycopy(length, 0, out, 1, length.length);
        System.arraycopy(content, 0, out, 1 + length.length, content.length);
        return out;
    }

    /**
     * Độ dài kiểu DER. Dưới 128 thì một byte; từ 128 trở lên phải dùng dạng dài
     * ({@code 0x80 | số byte} rồi tới các byte big-endian) — key RSA 2048 luôn rơi vào nhánh này,
     * nên viết sai nhánh dài là hỏng mọi trường hợp thật.
     */
    private static byte[] derLength(int length) {
        if (length < 0x80) {
            return new byte[]{(byte) length};
        }
        int byteCount = 0;
        for (int remaining = length; remaining > 0; remaining >>>= 8) {
            byteCount++;
        }
        byte[] out = new byte[1 + byteCount];
        out[0] = (byte) (0x80 | byteCount);
        for (int i = byteCount; i >= 1; i--) {
            out[i] = (byte) (length & 0xFF);
            length >>>= 8;
        }
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) {
            total += part.length;
        }
        byte[] out = new byte[total];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }

    private static KeyPair generateEphemeralKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException("F06: không sinh được cặp RSA tạm cho chế độ giả", e);
        }
    }
}
