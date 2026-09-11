package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** RV D5 — body của {@code POST /api/v1/review/comments/{id}/reactions}. Luật emoji kiểm ở service (1303). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AddReactionRequest {

    @NotBlank
    @Size(max = 64)
    private String emoji;
}
