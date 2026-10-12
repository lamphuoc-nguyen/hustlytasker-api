package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.*;

/**
 * Spec v2 §10 guided "Submit" — POST /tasks/{id}/submit {version, productLink?, notes?}. Đang thực hiện / Revision / A4 →
 * A2. {@code productLink} is the "submit by link" of today's delivery (optional: a cut uploaded on the review page needs
 * none); null keeps the link the task already has. Version is required like every task write (A4 CAS).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SubmitTaskRequest {

    @NotNull(message = "version không được để trống")
    private Integer version;

    @Size(max = 2_000, message = "productLink tối đa 2000 ký tự")
    private String productLink;

    @Size(max = 5_000, message = "notes tối đa 5000 ký tự")
    private String notes;
}
