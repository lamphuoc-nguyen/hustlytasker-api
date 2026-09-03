package xyz.hustlytasker.portal.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Body của {@code POST /api/v1/portal/share/{token}/unlock} — H7.
 *
 * <p>Trường tên {@code passphrase}, không phải {@code password} như {@code UnlockShareRequest} của F08:
 * cột nó đối chiếu là {@code ClientShareLink.passphraseHash} (F08 dùng {@code ShareLink.passwordHash}).
 * Giữ tên khớp cột giúp một người đọc request log tìm đúng bảng ngay, và nhắc rằng đây là hai không
 * gian token tách biệt chứ không phải cùng một luồng.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UnlockPortalRequest {

    @NotBlank(message = "Mật khẩu không được để trống")
    private String passphrase;
}
