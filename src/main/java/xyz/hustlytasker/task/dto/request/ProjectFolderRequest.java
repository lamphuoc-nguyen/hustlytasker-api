package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

// Velox project folders (V32) — create takes clientId + name; rename takes name only (clientId is ignored).
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectFolderRequest {

    private Integer clientId;

    @NotBlank(message = "Tên thư mục không được để trống")
    @Size(max = 80, message = "Tên thư mục tối đa 80 ký tự")
    private String name;
}
