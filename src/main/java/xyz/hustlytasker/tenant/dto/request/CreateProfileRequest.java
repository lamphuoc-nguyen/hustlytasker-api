package xyz.hustlytasker.tenant.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateProfileRequest {

    @NotBlank(message = "Tên Profile không được để trống")
    @Size(min = 1, max = 100, message = "Tên Profile phải từ 1 đến 100 ký tự")
    private String name;
}
