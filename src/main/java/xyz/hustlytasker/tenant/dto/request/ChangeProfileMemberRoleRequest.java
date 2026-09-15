package xyz.hustlytasker.tenant.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.*;
import xyz.hustlytasker.tenant.entity.ProfileRole;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ChangeProfileMemberRoleRequest {

    // AF D2: chỉ ADMIN hoặc USER được nhận — OWNER đi qua ownership-transfer, CLIENT là quyền portal. Kiểm ở service (1343), không
    // ở đây, để body "OWNER" nhận đúng mã nghiệp vụ thay vì lỗi validation chung.
    @NotNull(message = "Vai trò không được để trống")
    private ProfileRole role;
}
