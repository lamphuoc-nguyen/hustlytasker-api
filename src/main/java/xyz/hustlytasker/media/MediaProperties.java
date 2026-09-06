package xyz.hustlytasker.media;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * P8 Giai đoạn F — cấu hình kho ảnh công khai.
 *
 * <p>Cố ý TÁCH khỏi {@code app.review.r2.*}: dùng chung tiền tố sẽ ngầm nói hai kho là một, trong
 * khi chúng có bất biến khác nhau (xem {@code package-info}). Chúng có thể trỏ vào cùng một tài
 * khoản R2, nhưng {@code bucket} nên khác — bucket của F06 chứa BẢN GỐC riêng tư, bucket này chứa
 * ảnh CÔNG KHAI ai cũng đọc được qua {@code publicBaseUrl}.
 */
@Component
@Getter
@Setter
@ConfigurationProperties(prefix = "app.media")
public class MediaProperties {

    /** {@code true} ⇒ dùng adapter giả trong bộ nhớ, không gọi R2. Mặc định bật để test/dev chạy được. */
    private boolean mock = true;

    /**
     * Đường dẫn tới binary ImageMagick. Trên Alpine (`apk add imagemagick imagemagick-webp`) là
     * {@code magick}. Để trống ⇒ coi như không có công cụ xử lý ảnh và mọi lượt upload bị từ chối
     * bằng lỗi rõ ràng thay vì 500.
     */
    private String imageMagickBinary = "magick";

    /** Trần số điểm ảnh ĐỌC TỪ HEADER trước khi decode — chống "bom giải nén". Xem MediaService. */
    private long maxPixels = 50_000_000L;

    /** Số lượt xử lý ảnh chạy song song tối đa. Bảo vệ RAM của VPS 2GB. */
    private int maxConcurrentProcessing = 2;

    /** Giây tối đa cho một lượt gọi ImageMagick trước khi giết tiến trình. */
    private int processTimeoutSeconds = 20;

    private R2 r2 = new R2();

    @Getter
    @Setter
    public static class R2 {
        private String accountId = "";
        private String accessKeyId = "";
        private String secretAccessKey = "";
        private String bucket = "hustly-public";
        /** Tiền tố URL công khai của bucket, vd. {@code https://cdn.hustlytasker.xyz}. */
        private String publicBaseUrl = "";
    }
}
