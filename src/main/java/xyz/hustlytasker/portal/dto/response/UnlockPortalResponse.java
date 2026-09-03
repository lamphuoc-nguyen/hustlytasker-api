package xyz.hustlytasker.portal.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * H7 — token mở khoá thô, chỉ trả về đúng một lần trong response body này. DB chỉ giữ sha256 của nó
 * ({@code ClientShareLinkUnlock.tokenHash}), đúng nguyên tắc "hiển thị 1 lần, không lưu bản gốc" mà
 * {@code ClientShareLink} và {@code GuestSession} đã dùng.
 *
 * <p>Client gửi lại giá trị này ở header {@code X-Portal-Unlock-Token} trên MỌI request tới
 * {@code /api/v1/portal/share/{token}/**} về sau.
 */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UnlockPortalResponse {
    private String unlockToken;
}
