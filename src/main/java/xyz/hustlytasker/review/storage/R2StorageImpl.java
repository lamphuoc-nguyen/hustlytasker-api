package xyz.hustlytasker.review.storage;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.UploadPartCopyRequest;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.UploadPartPresignRequest;
import xyz.hustlytasker.review.config.ReviewProperties;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Bản thật, nói S3 API với Cloudflare R2.
 *
 * <p><b>Fail-fast có chủ đích:</b> constructor ném ngay nếu thiếu credential. Lựa chọn thay thế —
 * boot xong rồi mới vỡ lúc user kéo file vào — tệ hơn nhiều: lỗi xuất hiện cách nguyên nhân vài
 * ngày, và version đã kịp nằm lại DB ở trạng thái UPLOADING. Cùng khuôn với
 * {@code GoogleOAuth2ClientConfig} (thiếu 1 trong 2 biến thì fail lúc boot) mà F01-4 đã dựng.
 *
 * <p>Muốn chạy không cần credential thì đặt {@code app.review.mock=true}: bean này không được tạo và
 * {@link FakeR2Storage} lên thay. KHÔNG có trạng thái thứ ba kiểu "có bean nhưng không hoạt động".
 *
 * <p>Ghi chú R2: region luôn là {@code auto}, endpoint là
 * {@code https://<accountId>.r2.cloudflarestorage.com}. R2 không tính egress, nên presign GET cho
 * Mux kéo file về không tốn băng thông tính tiền.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.review.mock", havingValue = "false", matchIfMissing = true)
public class R2StorageImpl implements R2Storage {

    private final S3Client s3;
    private final S3Presigner presigner;
    private final String bucket;

    public R2StorageImpl(ReviewProperties properties) {
        ReviewProperties.R2 r2 = properties.getR2();
        requireConfigured("R2_ACCOUNT_ID", r2.getAccountId());
        requireConfigured("R2_ACCESS_KEY_ID", r2.getAccessKeyId());
        requireConfigured("R2_SECRET_ACCESS_KEY", r2.getSecretAccessKey());
        requireConfigured("R2_BUCKET", r2.getBucket());

        URI endpoint = URI.create("https://" + r2.getAccountId() + ".r2.cloudflarestorage.com");
        var credentials = StaticCredentialsProvider.create(
                AwsBasicCredentials.create(r2.getAccessKeyId(), r2.getSecretAccessKey()));

        this.bucket = r2.getBucket();
        this.s3 = S3Client.builder()
                .endpointOverride(endpoint)
                .region(Region.of("auto"))
                .credentialsProvider(credentials)
                .build();
        this.presigner = S3Presigner.builder()
                .endpointOverride(endpoint)
                .region(Region.of("auto"))
                .credentialsProvider(credentials)
                .build();
        log.info("F06 R2Storage: dùng bucket thật {} tại {}", bucket, endpoint);
    }

    private static void requireConfigured(String envName, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "F06: biến môi trường " + envName + " đang trống nhưng app.review.mock=false. "
                            + "Điền credential R2/Mux, hoặc đặt REVIEW_MOCK=true để chạy bằng adapter giả.");
        }
    }

    @Override
    public String createMultipartUpload(String key, String contentType) {
        return s3.createMultipartUpload(CreateMultipartUploadRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(contentType)
                .build()).uploadId();
    }

    @Override
    public List<PresignedPart> presignUploadParts(String key, String uploadId, int partsTotal, Duration ttl) {
        List<PresignedPart> parts = new ArrayList<>(partsTotal);
        for (int partNumber = 1; partNumber <= partsTotal; partNumber++) {
            var presigned = presigner.presignUploadPart(UploadPartPresignRequest.builder()
                    .signatureDuration(ttl)
                    .uploadPartRequest(UploadPartRequest.builder()
                            .bucket(bucket)
                            .key(key)
                            .uploadId(uploadId)
                            .partNumber(partNumber)
                            .build())
                    .build());
            parts.add(new PresignedPart(partNumber, presigned.url().toString()));
        }
        return parts;
    }

    @Override
    public String presignPutObject(String key, String contentType, Duration ttl) {
        return presigner.presignPutObject(PutObjectPresignRequest.builder()
                .signatureDuration(ttl)
                .putObjectRequest(PutObjectRequest.builder()
                        .bucket(bucket)
                        .key(key)
                        .contentType(contentType)
                        .build())
                .build()).url().toString();
    }

    @Override
    public void completeMultipartUpload(String key, String uploadId, List<UploadedPart> parts) {
        List<CompletedPart> completed = parts.stream()
                .sorted(Comparator.comparingInt(UploadedPart::partNumber))
                .map(part -> CompletedPart.builder()
                        .partNumber(part.partNumber())
                        .eTag(part.etag())
                        .build())
                .toList();
        s3.completeMultipartUpload(CompleteMultipartUploadRequest.builder()
                .bucket(bucket)
                .key(key)
                .uploadId(uploadId)
                .multipartUpload(CompletedMultipartUpload.builder().parts(completed).build())
                .build());
    }

    @Override
    public void abortMultipartUpload(String key, String uploadId) {
        if (SINGLE_PART_UPLOAD_ID.equals(uploadId)) {
            return;
        }
        try {
            s3.abortMultipartUpload(AbortMultipartUploadRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .uploadId(uploadId)
                    .build());
        } catch (S3Exception e) {
            // Abort là thao tác dọn dẹp: multipart đã bị abort/complete trước đó thì R2 trả 404.
            // Ném tiếp sẽ biến một lần dọn thừa thành 500 cho user, trong khi trạng thái mong muốn
            // (không còn multipart treo) đã đạt được rồi.
            log.warn("F06: abortMultipartUpload bỏ qua lỗi cho key={} uploadId={}: {}", key, uploadId, e.getMessage());
        }
    }

    @Override
    public Optional<StoredObject> headObject(String key) {
        try {
            var response = s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build());
            return Optional.of(new StoredObject(response.contentLength(), response.contentType()));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw e;
        }
    }

    @Override
    public String presignGetObject(String key, Duration ttl) {
        return presigner.presignGetObject(GetObjectPresignRequest.builder()
                .signatureDuration(ttl)
                .getObjectRequest(GetObjectRequest.builder().bucket(bucket).key(key).build())
                .build()).url().toString();
    }

    @Override
    public String presignGetObject(String key, Duration ttl, String downloadFileName) {
        // response-content-disposition nằm TRONG chữ ký: client không sửa được tên tải về mà không làm hỏng URL.
        return presigner.presignGetObject(GetObjectPresignRequest.builder()
                .signatureDuration(ttl)
                .getObjectRequest(GetObjectRequest.builder()
                        .bucket(bucket)
                        .key(key)
                        .responseContentDisposition(ContentDispositions.attachment(downloadFileName))
                        .build())
                .build()).url().toString();
    }

    @Override
    public String presignViewObject(String key, Duration ttl, String responseContentType) {
        // response-content-type nằm TRONG chữ ký, như disposition ở trên: client không đổi được kiểu phục vụ mà không làm hỏng URL.
        return presigner.presignGetObject(GetObjectPresignRequest.builder()
                .signatureDuration(ttl)
                .getObjectRequest(GetObjectRequest.builder()
                        .bucket(bucket)
                        .key(key)
                        .responseContentType(responseContentType)
                        .build())
                .build()).url().toString();
    }

    @Override
    public byte[] readHead(String key, int byteCount) {
        try {
            // Range-request: chỉ vài chục byte đầu rời R2, không tải cả file về VPS.
            ResponseBytes<?> bytes = s3.getObjectAsBytes(GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .range("bytes=0-" + (byteCount - 1))
                    .build());
            return bytes.asByteArray();
        } catch (NoSuchKeyException e) {
            return new byte[0];
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return new byte[0];
            }
            throw e;
        }
    }

    @Override
    public void deleteObject(String key) {
        s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    }

    /** Trần một lệnh {@code CopyObject} của S3 (R2 tương thích): 5 GiB. Trên đó phải chép theo dải bằng {@code UploadPartCopy}. */
    private static final long COPY_OBJECT_MAX_BYTES = 5L * 1024 * 1024 * 1024;
    /** Dải mỗi part khi chép multipart — 1 GiB ⇒ tối đa ~5000 part cho object 5 TB, dưới trần 10 000 part. */
    private static final long COPY_PART_BYTES = 1L * 1024 * 1024 * 1024;

    /**
     * AF A1.3 — ⚠️ chưa chạy trên R2 thật (bài học Paddle 2026-09-10: test stub không thay được sandbox). Kiểm khi có bucket:
     * (1) object nhỏ đi {@code CopyObject}; (2) object > 5 GiB đi {@code UploadPartCopy} — R2 hỗ trợ cả hai theo tài liệu S3 API.
     */
    @Override
    public void copyObject(String sourceKey, String targetKey) {
        StoredObject source = headObject(sourceKey)
                .orElseThrow(() -> new IllegalStateException("R2: không có object nguồn " + sourceKey));
        if (source.sizeBytes() <= COPY_OBJECT_MAX_BYTES) {
            s3.copyObject(CopyObjectRequest.builder()
                    .sourceBucket(bucket).sourceKey(sourceKey)
                    .destinationBucket(bucket).destinationKey(targetKey)
                    .build());
            return;
        }
        String uploadId = s3.createMultipartUpload(CreateMultipartUploadRequest.builder()
                .bucket(bucket).key(targetKey).contentType(source.contentType()).build()).uploadId();
        try {
            List<CompletedPart> parts = new ArrayList<>();
            int partNumber = 1;
            for (long start = 0; start < source.sizeBytes(); start += COPY_PART_BYTES, partNumber++) {
                long end = Math.min(start + COPY_PART_BYTES, source.sizeBytes()) - 1;
                var copied = s3.uploadPartCopy(UploadPartCopyRequest.builder()
                        .sourceBucket(bucket).sourceKey(sourceKey)
                        .destinationBucket(bucket).destinationKey(targetKey)
                        .uploadId(uploadId).partNumber(partNumber)
                        .copySourceRange("bytes=" + start + "-" + end)
                        .build());
                parts.add(CompletedPart.builder().partNumber(partNumber).eTag(copied.copyPartResult().eTag()).build());
            }
            s3.completeMultipartUpload(CompleteMultipartUploadRequest.builder()
                    .bucket(bucket).key(targetKey).uploadId(uploadId)
                    .multipartUpload(CompletedMultipartUpload.builder().parts(parts).build())
                    .build());
        } catch (RuntimeException e) {
            abortMultipartUpload(targetKey, uploadId);
            throw e;
        }
    }

    @Override
    public List<ListedObject> listObjects(String prefix) {
        List<ListedObject> out = new java.util.ArrayList<>();
        // ListObjectsV2 trả tối đa 1000 key/trang; paginator tự theo continuation token.
        s3.listObjectsV2Paginator(software.amazon.awssdk.services.s3.model.ListObjectsV2Request.builder()
                        .bucket(bucket)
                        .prefix(prefix)
                        .build())
                .contents()
                .forEach(o -> out.add(new ListedObject(o.key(), o.size() == null ? 0L : o.size(), o.lastModified())));
        return out;
    }

    @Override
    public void putObject(String key, java.nio.file.Path file, String contentType) {
        // RequestBody.fromFile đọc từ đĩa theo luồng — preview chỉ vài trăm KB nhưng không có lý do nạp nó vào heap.
        s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(),
                software.amazon.awssdk.core.sync.RequestBody.fromFile(file));
    }

    @Override
    public java.io.InputStream openObjectStream(String key) {
        // ResponseInputStream tự stream byte về, KHÔNG tải cả object vào bộ nhớ trước — bắt buộc cho
        // một video có thể nặng hàng GB. Đây là ngoại lệ duy nhất của bất biến "bytes never touch VPS",
        // xem javadoc R2Storage.openObjectStream.
        return s3.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build());
    }
}
