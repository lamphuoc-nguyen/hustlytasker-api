package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Replaces a project's brief. {@code brief} is rich-text HTML from the frontend's notes editor (sanitized
 * there, same contract as task notes); {@code null} or blank clears it.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetClientBriefRequest {

    @Size(max = 50_000, message = "brief tối đa 50000 ký tự")
    private String brief;
}
