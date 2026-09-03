package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * H7 — body của {@code PUT .../crm/share-links/{linkId}/passphrase}.
 *
 * <p><b>Cố ý KHÔNG có {@code @NotBlank}</b>, khác mọi DTO mật khẩu khác của dự án: {@code null} hoặc
 * rỗng ở đây <i>có nghĩa</i> — nó là lệnh <b>gỡ</b> mật khẩu. Xem javadoc
 * {@code ClientShareLinkAdminService#setClientShareLinkPassphrase}.
 *
 * <p>{@code @Size} trần 72 byte là giới hạn cứng của BCrypt — quá đó, các byte thừa bị cắt <b>im lặng</b>
 * và mật khẩu "dài hơn" lại không mạnh hơn. Đây đúng là bẫy F01-11 đã phải vá cho mật khẩu tài khoản;
 * chặn ngay ở tầng DTO để nó không lặp lại lần thứ hai qua một cửa khác.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetShareLinkPassphraseRequest {

    @Size(max = 72, message = "Mật khẩu không được dài quá 72 ký tự")
    private String passphrase;
}
