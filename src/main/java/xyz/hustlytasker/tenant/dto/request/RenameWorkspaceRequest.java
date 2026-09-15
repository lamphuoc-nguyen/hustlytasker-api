package xyz.hustlytasker.tenant.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RenameWorkspaceRequest {

    // AF D1 (D-AF-15): đúng luật của CreateWorkspaceRequest.name — đường sửa không được lỏng hay chặt hơn đường tạo.
    @NotBlank(message = "Tên Workspace không được để trống")
    @Size(min = 1, max = 100, message = "Tên Workspace phải từ 1 đến 100 ký tự")
    private String name;
}
