package xyz.hustlytasker.analytics.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * P4 {@code F1} — một sự kiện trong lô.
 *
 * <p>Đúng ba trường của {@code TrackingEventPayload} hệ cũ ({@code eventType}, {@code featureName},
 * {@code metadata?}). {@code sessionId}/{@code userId}/{@code createdAt} <b>không</b> có ở đây: hệ cũ
 * cũng tự điền chúng lúc đẩy vào buffer, và cả ba là thứ client không được nói.
 *
 * <h2>{@code eventType} và {@code featureName} là chuỗi TỰ DO, cố ý</h2>
 * Không enum. Hệ cũ ghi {@code eventType = 'PAGE_VIEW'} và {@code featureName} = đường dẫn trang
 * ({@code /legacy-mar-2026/admin/queue}); {@code getFrictionData} thì nhận biết thêm
 * {@code 'REVISION'}/{@code 'ERROR'} để nhân trọng số. Một enum sẽ phải liệt kê trước mọi thứ client
 * sẽ đo trong tương lai và làm mỗi sự kiện mới thành một lượt deploy backend — đúng ngược với mục
 * đích của một phễu đo lường. Trần độ dài thì có, vì cột là {@code text} không giới hạn.
 *
 * <h2>{@code metadata}: {@code Map}, KHÔNG phải {@code String}</h2>
 * Kiểu {@code Map} làm Jackson tự từ chối mọi thứ không phải một object JSON ngay ở tầng bind — số,
 * chuỗi, mảng, và cả scalar {@code null} lồng trong một mảng. Đó là lá chắn đầu tiên chống đúng thứ
 * đang có thật trong bảng: <b>100% hàng {@code Event} trên Neon mang JSON scalar {@code null}</b>
 * ({@code P4-29}). Nhận {@code String} rồi tự parse sẽ mời đúng loại dữ liệu đó quay lại.
 *
 * <p>⚠️ <b>Nội dung bên trong KHÔNG được server diễn giải, và cũng không đường đọc nào trả nó ra</b>
 * ({@code H3}). Trần kích thước áp ở tầng service sau khi tuần tự hoá, vì {@code @Size} trên một
 * {@code Map} chỉ đếm số khoá chứ không biết giá trị dài bao nhiêu.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TrackEventItem {

    @NotBlank
    @Size(max = 64, message = "eventType tối đa 64 ký tự")
    private String eventType;

    @NotBlank
    @Size(max = 255, message = "featureName tối đa 255 ký tự")
    private String featureName;

    /** Tuỳ chọn. {@code null} ⇒ ghi SQL {@code NULL}, không bao giờ ghi JSON scalar {@code null}. */
    @Size(max = 30, message = "metadata tối đa 30 khoá")
    private Map<String, Object> metadata;
}
