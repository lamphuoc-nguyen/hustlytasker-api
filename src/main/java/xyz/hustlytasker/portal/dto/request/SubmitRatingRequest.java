package xyz.hustlytasker.portal.dto.request;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * Body của {@code POST /api/v1/portal/share/{token}/tasks/{taskId}/rating} — F09 D2.
 *
 * <p>Khoảng 1-5 là chặn kỹ thuật cơ bản (không có CHECK constraint nào ở DB — xem javadoc
 * {@code Rating}), KHÔNG phải một chính sách sản phẩm bịa ra: một chỗ chấm sao mà không có biên nào là để
 * ngỏ cho {@code -999} hay giá trị vô nghĩa khác đi thẳng vào DB.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SubmitRatingRequest {

    @NotNull(message = "Thiếu điểm chất lượng sáng tạo")
    @DecimalMin(value = "1", message = "Điểm phải từ 1 đến 5")
    @DecimalMax(value = "5", message = "Điểm phải từ 1 đến 5")
    private BigDecimal creativeQuality;

    @NotNull(message = "Thiếu điểm phản hồi")
    @DecimalMin(value = "1", message = "Điểm phải từ 1 đến 5")
    @DecimalMax(value = "5", message = "Điểm phải từ 1 đến 5")
    private BigDecimal responsiveness;

    @NotNull(message = "Thiếu điểm giao tiếp")
    @DecimalMin(value = "1", message = "Điểm phải từ 1 đến 5")
    @DecimalMax(value = "5", message = "Điểm phải từ 1 đến 5")
    private BigDecimal communication;

    @Size(max = 5000)
    private String qualitativeFeedback;
}
