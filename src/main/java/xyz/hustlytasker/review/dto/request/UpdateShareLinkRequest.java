package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * RV F4 — body của {@code PATCH /api/v1/review/shares/{id}}. Mọi trường vắng (null) = giữ nguyên.
 *
 * <ul>
 *   <li>{@code password}: null = giữ nguyên · rỗng/khoảng trắng = GỠ mật khẩu · khác = ĐẶT mật khẩu mới (trim, 4–72, cổng
 *       {@code SHARE_LINK_PROTECTION}) — đúng hợp đồng "blank = clearing" của F15
 *       {@code ClientShareLinkAdminServiceImpl.setClientShareLinkPassphrase}. Cả hai nhánh có đổi đều xoá mọi
 *       {@code ShareLinkUnlock} của link ({@code RV-9}).</li>
 *   <li>{@code expiresAt} không có dạng "rỗng" nên có cờ riêng {@code clearExpiresAt}; cờ này thắng nếu gửi cả hai.</li>
 *   <li>{@code expectedRowVersion} tuỳ chọn như C3 (1292): có thì CAS với bản client đang thấy, không thì CAS với bản vừa nạp
 *       (hai PATCH đồng thời vẫn chỉ một cái thắng).</li>
 * </ul>
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateShareLinkRequest {

    @PositiveOrZero
    private Integer expectedRowVersion;

    @Size(max = 120)
    private String name;

    private Boolean allowComments;

    private Boolean allowDownload;

    private Boolean downloadOnlyWhenApproved;

    private Boolean showAllVersions;

    private String password;

    private LocalDateTime expiresAt;

    private Boolean clearExpiresAt;
}
