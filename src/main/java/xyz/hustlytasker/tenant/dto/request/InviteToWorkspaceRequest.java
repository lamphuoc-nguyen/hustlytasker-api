package xyz.hustlytasker.tenant.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.*;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InviteToWorkspaceRequest {

    @NotBlank(message = "Email hoặc username không được để trống")
    private String usernameOrEmail;

    @NotNull(message = "Vai trò không được để trống")
    private WorkspaceRole role;

    @Size(max = 500, message = "Lời nhắn tối đa 500 ký tự")
    private String message;
}
