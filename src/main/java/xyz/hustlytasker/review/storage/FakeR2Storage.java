package xyz.hustlytasker.review.storage;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * R2 giả, giữ mọi thứ trong bộ nhớ. Bật bằng {@code app.review.mock=true} (mặc định ở profile
 * {@code local}, tức là ở toàn bộ test) — quyết định A12, cùng khuôn {@code NoOpEmailServiceImpl}.
 *
 * <p>Mục đích: chạy được TOÀN BỘ luồng F06 end-to-end mà không cần credential thật, vì credential
 * R2/Mux còn đang chờ (A8). Không có nó thì mọi integration test của F06 bị chặn cho tới khi có
 * secret, và đó là cách chắc chắn nhất để code không bao giờ được test.
 *
 * <p><b>Đây KHÔNG phải bản dùng được ở production.</b> Nó không lưu bền, không chia sẻ giữa nhiều
 * instance, và {@link #presignPutObject} trả URL không PUT lên đâu cả. Test muốn giả lập "browser đã
 * up xong" thì gọi thẳng {@link #putForTest(String, byte[], String)}.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.review.mock", havingValue = "true")
public class FakeR2Storage implements R2Storage {

    private static final String FAKE_HOST = "http://fake-r2.local";

    private final Map<String, StoredBlob> objects = new ConcurrentHashMap<>();
    private final Map<String, String> openMultipartUploads = new ConcurrentHashMap<>();
    private final AtomicLong uploadIdSequence = new AtomicLong();

    public FakeR2Storage() {
        log.warn("F06: đang chạy FakeR2Storage (app.review.mock=true) — KHÔNG có file nào lên R2 thật.");
    }

    // ---- API test-only, không thuộc R2Storage ----------------------------------------------------

    /** Giả lập việc browser PUT xong file lên R2 (hoặc Mux ghi thumbnail). */
    public void putForTest(String key, byte[] content, String contentType) {
        putForTest(key, content, contentType, Instant.now());
    }

    /** RV D6 — kèm mốc sửa, cho test janitor dọn ảnh đính kèm mồ côi theo tuổi object. */
    public void putForTest(String key, byte[] content, String contentType, Instant lastModified) {
        objects.put(key, new StoredBlob(content, contentType, lastModified));
    }

    public void putForTest(String key, String content, String contentType) {
        putForTest(key, content.getBytes(StandardCharsets.UTF_8), contentType);
    }

    public boolean exists(String key) {
        return objects.containsKey(key);
    }

    public boolean hasOpenMultipart(String uploadId) {
        return openMultipartUploads.containsKey(uploadId);
    }

    public void reset() {
        objects.clear();
        openMultipartUploads.clear();
    }

    // ---- R2Storage --------------------------------------------------------------------------------

    @Override
    public String createMultipartUpload(String key, String contentType) {
        String uploadId = "fake-upload-" + uploadIdSequence.incrementAndGet();
        openMultipartUploads.put(uploadId, key);
        return uploadId;
    }

    @Override
    public List<PresignedPart> presignUploadParts(String key, String uploadId, int partsTotal, Duration ttl) {
        List<PresignedPart> parts = new ArrayList<>(partsTotal);
        for (int partNumber = 1; partNumber <= partsTotal; partNumber++) {
            parts.add(new PresignedPart(partNumber,
                    FAKE_HOST + "/" + key + "?uploadId=" + uploadId + "&partNumber=" + partNumber));
        }
        return parts;
    }

    @Override
    public String presignPutObject(String key, String contentType, Duration ttl) {
        return FAKE_HOST + "/" + key + "?singlePart=true";
    }

    @Override
    public void completeMultipartUpload(String key, String uploadId, List<UploadedPart> parts) {
        if (openMultipartUploads.remove(uploadId) == null) {
            // Cùng hình dạng lỗi với R2 thật khi complete một uploadId không tồn tại: caller phải
            // revertFinalizeClaim (edge2) chứ không được coi là thành công.
            throw new IllegalStateException("FakeR2Storage: uploadId không tồn tại hoặc đã đóng: " + uploadId);
        }
        // Nếu test đã putForTest sẵn nội dung thì giữ nguyên; chưa có thì dựng một object rỗng có
        // kích thước suy từ số part, đủ để headObject trả về thứ gì đó hợp lý.
        objects.computeIfAbsent(key, k -> new StoredBlob(new byte[0], "application/octet-stream", Instant.now()));
    }

    @Override
    public void abortMultipartUpload(String key, String uploadId) {
        openMultipartUploads.remove(uploadId);
    }

    @Override
    public Optional<StoredObject> headObject(String key) {
        return Optional.ofNullable(objects.get(key))
                .map(blob -> new StoredObject(blob.content().length, blob.contentType()));
    }

    @Override
    public String presignGetObject(String key, Duration ttl) {
        return FAKE_HOST + "/" + key + "?ttlSeconds=" + ttl.toSeconds();
    }

    @Override
    public String presignGetObject(String key, Duration ttl, String downloadFileName) {
        // Cùng tên tham số query mà S3 presigner đặt, để test đọc được disposition như trên URL thật.
        return presignGetObject(key, ttl) + "&response-content-disposition=" + java.net.URLEncoder.encode(
                ContentDispositions.attachment(downloadFileName), java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override
    public String presignViewObject(String key, Duration ttl, String responseContentType) {
        return presignGetObject(key, ttl) + "&response-content-type=" + java.net.URLEncoder.encode(
                responseContentType, java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override
    public byte[] readHead(String key, int byteCount) {
        StoredBlob blob = objects.get(key);
        if (blob == null) {
            return new byte[0];
        }
        return Arrays.copyOf(blob.content(), Math.min(byteCount, blob.content().length));
    }

    @Override
    public void deleteObject(String key) {
        objects.remove(key);
    }

    @Override
    public void copyObject(String sourceKey, String targetKey) {
        StoredBlob source = objects.get(sourceKey);
        if (source == null) {
            throw new IllegalStateException("FakeR2Storage: không có object nguồn " + sourceKey);
        }
        objects.put(targetKey, new StoredBlob(source.content(), source.contentType(), Instant.now()));
    }

    @Override
    public List<ListedObject> listObjects(String prefix) {
        List<ListedObject> out = new ArrayList<>();
        objects.forEach((key, blob) -> {
            if (key.startsWith(prefix)) {
                out.add(new ListedObject(key, blob.content().length, blob.lastModified()));
            }
        });
        return out;
    }

    @Override
    public void putObject(String key, java.nio.file.Path file, String contentType) {
        try {
            objects.put(key, new StoredBlob(java.nio.file.Files.readAllBytes(file), contentType, Instant.now()));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** Test-only: kiểu đã lưu của object (null nếu không có) — kiểm preview được ghi đúng {@code image/webp}. */
    public String contentTypeOf(String key) {
        StoredBlob blob = objects.get(key);
        return blob == null ? null : blob.contentType();
    }

    @Override
    public java.io.InputStream openObjectStream(String key) {
        StoredBlob blob = objects.get(key);
        return new java.io.ByteArrayInputStream(blob == null ? new byte[0] : blob.content());
    }

    private record StoredBlob(byte[] content, String contentType, Instant lastModified) {}
}
