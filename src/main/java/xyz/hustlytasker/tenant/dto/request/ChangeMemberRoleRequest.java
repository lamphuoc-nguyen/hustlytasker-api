package xyz.hustlytasker.tenant.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.*;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ChangeMemberRoleRequest {

    @NotNull(message = "Vai trò không được để trống")
    private WorkspaceRole role;
}
