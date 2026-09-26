package xyz.hustlytasker.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * F15 msg#31 {@code createClientShareLink} trả về, và msg#34 {@code listClientShareLinks}. {@code url} chỉ
 * khác {@code null} ở phản hồi TẠO MỚI (msg#31 "hiển thị đúng 1 lần") — {@code listClientShareLinks} không
 * bao giờ set trường này vì {@code portal.sharelink.ClientShareLinkAdminService} không lưu token thô, chỉ
 * trả nó ra đúng một lần tại thời điểm tạo (xem javadoc {@code CreatedShareLink}).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClientShareLinkResponse {

    private String id;
    private Integer clientId;

    /** {@code /share/{rawToken}} — chỉ có giá trị ở phản hồi tạo mới, {@code null} ở mọi lượt liệt kê sau. */
    private String url;

    private LocalDateTime createdAt;
    private LocalDateTime revokedAt;
    private LocalDateTime expiresAt;
    private LocalDateTime lastAccessedAt;
    private Integer accessCount;
    /** VX-D28 — VIEWER / COMMENTER / APPROVER, read from the link's two permission flags. */
    private String role;
    /** VX-D28 — the invited guest this link belongs to; null = the project's general link. */
    private String guestEmail;

    /** VX-R08 — whether this link carries a password; a brand that requires one keeps password-less links shut. */
    private Boolean hasPassword;
}
