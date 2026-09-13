package xyz.hustlytasker.review.storage;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Cửa duy nhất của F06 nói chuyện với Cloudflare R2 (kho bản gốc).
 *
 * <p><b>Bất biến kiến trúc phải giữ:</b> không method nào ở đây nhận hay trả nội dung file lớn. Tất
 * cả đều là "ký một cái URL rồi đưa cho người khác" — browser PUT thẳng lên R2, Mux GET thẳng từ R2.
 * Byte không bao giờ đi qua VPS 2GB. Ngoại lệ duy nhất là {@link #readHead(String, int)}: đọc đúng
 * vài chục byte đầu để sniff magic-bytes, dùng range-request, không tải cả file.
 *
 * <p>Bất kỳ method mới nào làm file đi qua server (proxy upload, tự transcode, tự tạo thumbnail) đều
 * phá bất biến này — phải cân lại RAM/CPU trước khi thêm.
 */
public interface R2Storage {

    /**
     * Giá trị ghi vào cột NOT NULL {@code UploadSession.r2UploadId} khi upload chỉ có 1 part và không
     * tạo multipart thật trên R2. Không phải uploadId hợp lệ — mọi đường code phải kiểm hằng này
     * trước khi gọi complete/abort multipart.
     */
    String SINGLE_PART_UPLOAD_ID = "single-part";

    String createMultipartUpload(String key, String contentType);

    List<PresignedPart> presignUploadParts(String key, String uploadId, int partsTotal, Duration ttl);

    /** Upload 1 part: không có multipart, browser PUT thẳng vào object. */
    String presignPutObject(String key, String contentType, Duration ttl);

    void completeMultipartUpload(String key, String uploadId, List<UploadedPart> parts);

    void abortMultipartUpload(String key, String uploadId);

    /** {@code Optional.empty()} khi object không tồn tại — KHÔNG ném exception, vì "chưa up xong" là trạng thái bình thường. */
    Optional<StoredObject> headObject(String key);

    /** URL để Mux kéo file về (sequence #35). TTL phải dài hơn thời gian Mux xếp hàng + tải. */
    String presignGetObject(String key, Duration ttl);

    /**
     * RV H3 — như {@link #presignGetObject(String, Duration)}, nhưng R2 trả kèm {@code Content-Disposition: attachment} với
     * tên tải về ({@link ContentDispositions#attachment} — ASCII thay thế + {@code filename*} UTF-8). Dùng cho nút "tải" của
     * nhân viên; đường xem/Mux kéo file vẫn dùng bản không disposition.
     */
    String presignGetObject(String key, Duration ttl, String downloadFileName);

    /** Range-request vài byte đầu cho MagicByteSniffer. Trả mảng rỗng nếu object không tồn tại. */
    byte[] readHead(String key, int byteCount);

    /** Dọn rác khi version chết ở bước finalize (sequence #24). Idempotent: xoá object không tồn tại là no-op. */
    void deleteObject(String key);

    /**
     * AF A1.3 (D-AF-2, OPEN_ITEMS N43 (1)) — copy <b>server-side</b> {@code sourceKey} → {@code targetKey} trong cùng bucket
     * (S3 {@code CopyObject}; trên 5 GiB là {@code UploadPartCopy} theo dải). Vẫn trong bất biến của class: R2 tự chép, không
     * byte nào qua VPS. Dùng ở bước complete/claim để đưa object từ key staging (thứ link PUT còn hạn trỏ vào) sang key cuối
     * bất biến — sau đó PUT lại lên key staging không còn đổi được bản đang phục vụ. Nguồn không tồn tại ⇒ ném
     * {@code RuntimeException} (caller đã {@code headObject} trước đó nên đây là sự cố, không phải trạng thái bình thường).
     */
    void copyObject(String sourceKey, String targetKey);

    /**
     * F09 E3 ({@code DownloadZipRoute}, "archiver store mode from R2") — <b>NGOẠI LỆ DUY NHẤT</b> của
     * bất biến "bytes never touch VPS" mà javadoc class này đặt ra. Gộp nhiều object R2 thành một file
     * zip streaming bắt buộc phải đi qua một tiến trình nào đó đọc từng byte — không có cách nào server
     * "ký một URL rồi đưa cho người khác" làm hộ việc nén nhiều file thành một. Ngoại lệ này CHỈ được
     * dùng cho đường zip; mọi đường tải-một-file khác vẫn phải dùng {@link #presignGetObject}.
     *
     * <p>Caller phải đóng stream trả về (try-with-resources) — không thứ gì ở đây tự dọn giúp.
     */
    java.io.InputStream openObjectStream(String key);

    /**
     * RV D6 — liệt kê object dưới một tiền tố (phân trang bên trong, trả trọn). Chỉ metadata (key, size, mốc sửa), không
     * byte nào — vẫn trong bất biến của class. Dùng cho janitor dọn ảnh đính kèm mồ côi ({@code review-attach/}); đừng gọi
     * trên tiền tố rộng như gốc bucket.
     */
    List<ListedObject> listObjects(String prefix);

    /** RV D6 — một dòng của {@link #listObjects}. */
    record ListedObject(String key, long sizeBytes, java.time.Instant lastModified) {}

    record PresignedPart(int partNumber, String url) {}

    record UploadedPart(int partNumber, String etag) {}

    record StoredObject(long sizeBytes, String contentType) {}
}
