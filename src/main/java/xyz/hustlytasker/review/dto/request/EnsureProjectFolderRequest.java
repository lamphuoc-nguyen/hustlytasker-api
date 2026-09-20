package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Velox — {@code POST /api/v1/review/project-folders}. {@code name} is only used the first time (the folder's display name,
 * "/" swapped for "-"); after that the folder is found by {@code clientId} whatever it has been renamed to.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EnsureProjectFolderRequest {

    @NotBlank(message = "workspaceId không được để trống")
    private String workspaceId;

    @NotNull(message = "clientId không được để trống")
    @Positive(message = "clientId không hợp lệ")
    private Integer clientId;

    private String name;
}
