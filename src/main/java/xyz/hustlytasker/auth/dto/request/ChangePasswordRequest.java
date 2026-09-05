package xyz.hustlytasker.auth.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

/**
 * P8 Giai đoạn C — thân của {@code POST /api/v1/users/me/password}.
 *
 * <h2>Vì sao KHÔNG có {@code userId}</h2>
 * Cùng lý do {@code UpdateMyProfileRequest} của Giai đoạn B, nhưng ở đây hệ cũ đã trả giá đắt hơn
 * hẳn — <b>hai</b> lỗ liên tiếp trên cùng một hàm:
 * <ul>
 *   <li>"AUDIT R3" ({@code profile-actions.ts:537-539}): hàm chạy trên {@code userId} client gửi lên
 *       mà không đòi session — ai cũng đổi được mật khẩu của ai.</li>
 *   <li>"AUDIT R4 — BLOCKER" ({@code profile-actions.ts:579-582}): bản vá R3 buộc phần ĐỌC + kiểm
 *       mật khẩu hiện tại vào {@code targetId}, nhưng <b>bỏ sót phần GHI</b> — nó vẫn trỏ vào
 *       {@code userId} chưa tin cậy. Kết quả: mật khẩu hiện tại được kiểm trên hàng của KẺ GỌI, còn
 *       hash mới rơi vào hàng NẠN NHÂN. Chiếm tài khoản trọn vẹn, bằng chính bản vá của lỗ trước.</li>
 * </ul>
 * Bài học nằm ở lỗ thứ hai: khi một tham số định danh còn tồn tại, việc "đã buộc vào caller" phải
 * đúng ở <b>mọi</b> câu đọc và ghi, và không gì bắt lỗi hộ nếu sót một câu. DTO này vì vậy
 * <b>không có tham số định danh nào để mà buộc</b> — cùng nguyên tắc D3 / msg#4.
 *
 * <h2>Vì sao không có ràng buộc độ mạnh ở đây</h2>
 * Chỉ {@code @NotBlank}. Chính sách mật khẩu (độ dài tối thiểu, độ phức tạp, trần 72 byte của BCrypt,
 * blacklist) do {@code AuthServiceImpl.validatePasswordPolicy} giữ — C4 nói rõ: <b>tái dùng</b>
 * validator đã có của F01-11, không viết bản thứ hai. Đặt thêm {@code @Size}/{@code @Pattern} ở đây
 * sẽ tạo ra hai nguồn sự thật cho cùng một luật, và chúng sẽ lệch nhau ở lần sửa đầu tiên.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ChangePasswordRequest {

    @NotBlank(message = "Mật khẩu hiện tại không được để trống")
    private String currentPassword;

    @NotBlank(message = "Mật khẩu mới không được để trống")
    private String newPassword;
}
