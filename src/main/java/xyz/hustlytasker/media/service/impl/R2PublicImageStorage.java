package xyz.hustlytasker.media.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import xyz.hustlytasker.media.MediaProperties;
import xyz.hustlytasker.media.service.PublicImageStorage;

import java.net.URI;

/**
 * P8 Giai đoạn F — kho ảnh công khai thật, trên Cloudflare R2.
 *
 * <p>Client S3 RIÊNG, không dùng lại {@code R2StorageImpl} của F06 — xem {@code media/package-info}
 * cho hai lý do (vòng phụ thuộc, và bất biến "byte không đi qua VPS" của F06). Hai client có thể trỏ
 * cùng tài khoản R2 nhưng nên khác bucket: bucket kia chứa bản gốc RIÊNG TƯ.
 *
 * <p>⚠️ Không dùng {@code presigner}: ảnh ở đây là công khai, đọc qua {@code publicBaseUrl} chứ
 * không qua URL ký. Thêm presigner vào đây tức là kho này không còn công khai nữa, và cả bốn màn
 * hình hiển thị ảnh sẽ phải đổi theo.
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.media", name = "mock", havingValue = "false")
public class R2PublicImageStorage implements PublicImageStorage {

    private final S3Client s3;
    private final String bucket;
    private final String publicBaseUrl;

    public R2PublicImageStorage(MediaProperties properties) {
        MediaProperties.R2 r2 = properties.getR2();
        requireConfigured("MEDIA_R2_ACCOUNT_ID", r2.getAccountId());
        requireConfigured("MEDIA_R2_ACCESS_KEY_ID", r2.getAccessKeyId());
        requireConfigured("MEDIA_R2_SECRET_ACCESS_KEY", r2.getSecretAccessKey());
        requireConfigured("MEDIA_R2_BUCKET", r2.getBucket());
        requireConfigured("MEDIA_R2_PUBLIC_BASE_URL", r2.getPublicBaseUrl());

        URI endpoint = URI.create("https://" + r2.getAccountId() + ".r2.cloudflarestorage.com");
        this.bucket = r2.getBucket();
        this.publicBaseUrl = r2.getPublicBaseUrl().endsWith("/")
                ? r2.getPublicBaseUrl().substring(0, r2.getPublicBaseUrl().length() - 1)
                : r2.getPublicBaseUrl();
        this.s3 = S3Client.builder()
                .endpointOverride(endpoint)
                .region(Region.of("auto"))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(r2.getAccessKeyId(), r2.getSecretAccessKey())))
                .build();
        log.info("P8 media: kho ảnh công khai dùng bucket {} tại {}", bucket, endpoint);
    }

    @Override
    public String putPublicImage(String key, byte[] bytes, String contentType) {
        s3.putObject(PutObjectRequest.builder()
                        .bucket(bucket)
                        .key(key)
                        .contentType(contentType)
                        // Ảnh không bao giờ bị ghi đè (tên có timestamp), nên cache lâu là an toàn
                        // và là cách duy nhất để CDN không hỏi lại mỗi lần hiển thị avatar.
                        .cacheControl("public, max-age=31536000, immutable")
                        .build(),
                RequestBody.fromBytes(bytes));
        return publicBaseUrl + "/" + key;
    }

    private static void requireConfigured(String envName, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "P8 Giai đoạn F: biến môi trường " + envName + " đang trống nhưng app.media.mock=false. "
                            + "Điền credential R2 cho kho ảnh công khai, hoặc đặt MEDIA_MOCK=true.");
        }
    }
}
