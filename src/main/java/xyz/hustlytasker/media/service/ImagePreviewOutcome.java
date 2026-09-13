package xyz.hustlytasker.media.service;

/**
 * AF C2 (OPEN_ITEMS N45 (2)) — kết quả một lượt {@link MediaService#renderPreview}. Chia hai nhóm vì caller xử lý khác hẳn:
 * nhóm VĨNH VIỄN ghi lại để không ai thử nữa (khách nhận "không xem trước được"), nhóm TẠM để lượt sau thử lại.
 */
public enum ImagePreviewOutcome {

    /** File đích đã có ảnh webp. */
    RENDERED,

    /** Vĩnh viễn: header khai số điểm ảnh quá {@code app.media.max-pixels} — không decode. */
    TOO_LARGE,

    /** Vĩnh viễn: ImageMagick chạy nhưng không ra ảnh (file hỏng, định dạng thiếu delegate, quá thời gian). */
    UNPROCESSABLE,

    /** Tạm: hết lượt xử lý song song (semaphore dùng chung với avatar/logo) trong thời gian chờ. */
    BUSY,

    /** Tạm: không khởi động được tiến trình ImageMagick (thiếu binary — máy dev/CI, hoặc image cài thiếu). */
    TOOL_UNAVAILABLE;

    public boolean isPermanentFailure() {
        return this == TOO_LARGE || this == UNPROCESSABLE;
    }
}
