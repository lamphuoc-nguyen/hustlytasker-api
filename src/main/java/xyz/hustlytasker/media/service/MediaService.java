package xyz.hustlytasker.media.service;

import org.springframework.web.multipart.MultipartFile;

/**
 * P8 Giai đoạn F — nhận một ảnh do người dùng tải lên, xử lý, đẩy lên kho công khai, trả URL.
 *
 * <h2>⚠️ F1e — việc này chạy TRÊN THREAD CỦA REQUEST</h2>
 * Khác hẳn mô hình presigned của F06, nơi server không giữ byte nào. Ở đây mỗi request giữ toàn bộ
 * ảnh trong RAM, gọi một tiến trình ngoài, rồi đẩy lên R2. Đây là thứ ĐẦU TIÊN cần nhìn nếu p99 của
 * bốn endpoint upload xấu, và là lý do có {@code maxConcurrentProcessing}.
 *
 * <h2>Ba lớp bảo vệ RAM, theo thứ tự rẻ → đắt</h2>
 * <ol>
 *   <li><b>Trần dung lượng</b> theo từng {@link ImageVariant} (4–10 MB) — chặn trước khi đọc byte nào.</li>
 *   <li><b>Trần số điểm ảnh đọc từ HEADER</b> ({@code app.media.max-pixels}, mặc định 50 MP) — chặn
 *       "bom giải nén": một file JPEG 8 MB hoàn toàn hợp lệ có thể khai báo 30000×30000, và giải nén
 *       nó ra bitmap thô là ~3,6 GB. Trần dung lượng KHÔNG chặn được điều này, và VPS chỉ có 2 GB.
 *       Đây là lý do lớp này tồn tại dù diagram không vẽ.</li>
 *   <li><b>Semaphore</b> giới hạn số lượt xử lý song song, để N request đồng thời không nhân N lần
 *       bộ nhớ đỉnh.</li>
 * </ol>
 */
public interface MediaService {

    /**
     * @param variant quyết định trần dung lượng, kích thước, cách khớp khung và chất lượng
     * @param ownerId chỉ dùng để đặt tên file ({@code {prefix}-{ownerId}-{ts}.webp}, msg#9)
     * @param file    ảnh gốc từ {@code multipart/form-data}
     * @return URL công khai của ảnh đã xử lý
     */
    String storeImage(ImageVariant variant, String ownerId, MultipartFile file);

    /**
     * AF C2 (OPEN_ITEMS N45 (2), Q-AF-4 = (a)) — bản preview của một ảnh review: thu vừa {@code maxEdge}×{@code maxEdge} (không
     * phóng to), tự xoay theo EXIF, bỏ metadata (kể cả GPS), webp. <b>Không chạy trên thread request</b>: caller là executor riêng
     * của module {@code review}. Làm việc trên FILE (nguồn đã stream từ R2 ra đĩa) — không nạp ảnh vào heap — và dùng CHUNG
     * semaphore với {@link #storeImage}: RAM của VPS là một, hai đường không được cộng dồn bộ nhớ đỉnh.
     *
     * @param source ảnh gốc trên đĩa
     * @param target file đích (được ghi đè)
     * @return không bao giờ ném cho lỗi xử lý ảnh — mọi nhánh được phân loại, xem {@link ImagePreviewOutcome}
     */
    ImagePreviewOutcome renderPreview(java.nio.file.Path source, java.nio.file.Path target, int maxEdge);
}
