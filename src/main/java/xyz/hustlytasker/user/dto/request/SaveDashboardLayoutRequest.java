package xyz.hustlytasker.user.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;
import java.util.Map;

/**
 * {@code PUT /api/v1/users/me/dashboard-layout} — bố cục panel widget của CHÍNH người gọi.
 *
 * <p><b>Ghi đè toàn bộ, không phải merge.</b> Frontend luôn gửi trọn trạng thái đang hiển thị ({@code widgets} +
 * {@code sizePresets}) sau mỗi lần kéo/bật/đổi cỡ; không có trường nào mang nghĩa "giữ nguyên". Cùng lý do
 * {@code UpdateMyProfileRequest}: không có trường định danh người dùng nào, nên không có đường trỏ sang tài khoản khác.
 *
 * <p>Id widget chỉ kiểm ĐỊNH DẠNG, không kiểm danh mục: danh sách widget sống ở frontend, và bắt backend biết từng id
 * sẽ khiến mỗi widget mới phải deploy cả hai phía cùng lúc. Id lạ được lưu nguyên và frontend tự bỏ qua.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SaveDashboardLayoutRequest {

    public static final String WIDGET_ID_PATTERN = "^[A-Za-z][A-Za-z0-9_-]{0,63}$";
    public static final String SIZE_PRESET_PATTERN = "^(compact|comfortable|expanded)$";

    /** Trần kỹ thuật, không phải chính sách sản phẩm — hôm nay có 7 widget. */
    public static final int MAX_WIDGETS = 50;

    /** Id widget đang bật, theo thứ tự hiển thị. Rỗng hợp lệ (user tắt hết); trùng lặp bị gộp ở service. */
    @NotNull(message = "Danh sách widget là bắt buộc")
    @Size(max = MAX_WIDGETS, message = "Tối đa 50 widget")
    private List<@NotNull @Pattern(regexp = WIDGET_ID_PATTERN, message = "Id widget không hợp lệ") String> widgets;

    /** Id widget → cỡ. {@code null} = không widget nào đổi cỡ. */
    @Size(max = MAX_WIDGETS, message = "Tối đa 50 widget")
    private Map<
            @Pattern(regexp = WIDGET_ID_PATTERN, message = "Id widget không hợp lệ") String,
            @NotNull @Pattern(regexp = SIZE_PRESET_PATTERN, message = "Cỡ widget phải là compact, comfortable hoặc expanded") String
            > sizePresets;
}
