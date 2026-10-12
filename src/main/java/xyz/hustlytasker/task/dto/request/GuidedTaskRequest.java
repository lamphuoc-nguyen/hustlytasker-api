package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.*;

/**
 * Spec v2 §10 guided buttons without a payload — POST /tasks/{id}/start and POST /tasks/{id}/confirm-fix {version}. The
 * target is not the caller's to choose (the button IS the move), only the version for the CAS (A4, like claim/return).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GuidedTaskRequest {

    @NotNull(message = "version không được để trống")
    private Integer version;
}
