package xyz.hustlytasker.user.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.Size;
import lombok.*;

/**
 * P8 Giai đoạn B — thân của {@code PATCH /api/v1/users/me}.
 *
 * <h2>Vì sao KHÔNG có trường {@code userId}</h2>
 * Quyết định D3 của checklist P8, và nó đến thẳng từ msg#4 của sequence diagram, nguyên văn
 * <i>"bỏ qua userId từ client - chống IDOR"</i>. Hệ cũ từng nhận {@code userId} rồi ghi vào đúng
 * hàng đó — bất kỳ ai cũng sửa được email/nickname/phone của bất kỳ ai, tức chiếm tài khoản qua
 * đường quên-mật-khẩu-bằng-email ({@code profile-actions.ts:190-193}, ghi chú "AUDIT R2 —
 * CRITICAL fix"). Bản vá của hệ cũ là bỏ qua tham số; bản port này đi xa hơn một bước — <b>không
 * có tham số để mà bỏ qua</b>. Đây là diagram nói, không phải siết quyền tự phát.
 *
 * <h2>Vì sao KHÔNG có {@code email}</h2>
 * Hệ cũ cố tình không cho ghi ({@code profile-actions.ts:208-212}, "AUDIT HT-013 fix"): ghi thẳng
 * sẽ vượt qua bước xác thực OTP, cho phép nhận một email bất kỳ — kể cả của nạn nhân — rồi cướp
 * luồng đặt lại mật khẩu qua email. Đổi email phải đi luồng email-migration riêng. §6 của checklist
 * P8 cũng đã ghi "đổi email / đổi username — diagram không vẽ, không tự thêm".
 *
 * <h2>Vì sao KHÔNG có {@code paymentBankName} / {@code paymentAccountNum}</h2>
 * ⚠️ Mục B2 của checklist liệt kê hai trường này, và <b>đối chiếu hệ cũ cho thấy xếp nhầm chỗ</b>
 * (finding {@code P8-9}). Trong hệ cũ chỉ có ĐÚNG MỘT writer cho chúng:
 * {@code upload-actions.ts:105-106}, tức {@code uploadPaymentQr} — người dùng nhập tên ngân hàng
 * và số tài khoản trong CÙNG một form với ảnh QR, và cả ba đi chung một lượt ghi
 * ({@code PaymentQrUpload.tsx:128,137}). {@code updateProfile} của hệ cũ ghi đúng hai cột:
 * {@code nickname} và {@code phoneNumber}.
 *
 * <p>Mở một đường JSON ghi được số tài khoản mà không kèm ảnh QR sẽ là <b>NỚI</b> hành vi người
 * dùng — §1.1 cấm đổi hành vi theo cả hai chiều, không riêng chiều siết. Hai cột đó vì vậy đi theo
 * {@code uploadPaymentQr} ở <b>Giai đoạn F</b>, đúng chỗ hệ cũ đặt chúng. Chúng vẫn ĐỌC được ngay
 * từ giai đoạn này qua {@code UserResponse} (D4) — form cần hiển thị giá trị hiện có.
 *
 * <h2>{@code null} nghĩa là gì</h2>
 * Cả hai trường đều nullable và ngữ nghĩa là <b>ghi đè</b>, không phải merge-bỏ-qua: hệ cũ ghi
 * {@code data.nickname || null} vô điều kiện, nên gửi lên {@code null} hay chuỗi rỗng đều xoá giá
 * trị cũ. Giữ nguyên — xem javadoc {@code UserServiceImpl.updateMyProfile} cho chỗ chuỗi rỗng
 * được quy về {@code null}.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateMyProfileRequest {

    /**
     * Tên hiển thị ({@code "Tên hiển thị"} trên form hệ cũ). Không {@code @NotBlank}: xoá nickname
     * là một thao tác hợp lệ của hệ cũ.
     *
     * <p>⚠️ Trần 100 ký tự là <b>suy ra</b>, không phải diagram: cột là {@code text} không giới hạn
     * và hệ cũ không kiểm gì cả — cả action ({@code profile-actions.ts:206}) lẫn input
     * ({@code ProfileForm.tsx:137}, không có {@code maxLength}). Mục B3 của checklist cho phép
     * thêm giới hạn ĐỘ DÀI, và một cột text không trần là bề mặt nhồi dữ liệu. Trần đặt rộng có
     * chủ đích: 100 ký tự không cắt mất giá trị thật nào mà một người dùng đang có.
     */
    @Size(max = 100, message = "Tên hiển thị không được quá 100 ký tự")
    private String nickname;

    /**
     * Số điện thoại.
     *
     * <p>⚠️ <b>KHÔNG có ràng buộc ĐỊNH DẠNG</b> — mục B3 của checklist cấm thẳng: hệ cũ không
     * kiểm định dạng ({@code type="tel"} của HTML không validate gì), nên thêm một regex ở đây sẽ
     * từ chối những giá trị người dùng đang lưu được hôm nay (số có dấu cách, mã quốc gia, số máy
     * lẻ). Đó là SIẾT hành vi, §1.1 cấm. Chỉ trần độ dài, cùng lý lẽ {@code nickname}.
     */
    @Size(max = 30, message = "Số điện thoại không được quá 30 ký tự")
    private String phoneNumber;

    /**
     * V103 (deadline time zones) — the person's IANA time zone ({@code "Europe/London"}); the web sends the browser's zone.
     * Unlike the two fields above it is MERGED: absent/null keeps the stored zone, {@code ""} clears it (back to the
     * Asia/Ho_Chi_Minh default), an unknown id is 400. A body carrying only {@code timeZone} changes only the zone — it does
     * NOT clear the nickname and phone number (see {@link #touchesProfile()}).
     */
    @Size(max = 64, message = "timeZone is at most 64 characters")
    private String timeZone;

    /**
     * The request is a profile write (the legacy overwrite of nickname AND phone number): it carries a value for either
     * field ({@code ""} counts — it clears). False for a body that carries neither — e.g. {@code {"timeZone": "Europe/London"}},
     * the web's automatic zone sync, which must never wipe the profile. (The legacy form always sends both fields.)
     */
    @JsonIgnore
    public boolean touchesProfile() {
        return nickname != null || phoneNumber != null;
    }
}
