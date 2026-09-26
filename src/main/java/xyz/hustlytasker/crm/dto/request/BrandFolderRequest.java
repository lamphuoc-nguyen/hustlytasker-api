package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** V57 — the name of a brand folder, on create and on rename. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BrandFolderRequest {

    @NotBlank(message = "name không được để trống")
    @Size(max = 60, message = "Tên folder tối đa 60 ký tự")
    private String name;
}
