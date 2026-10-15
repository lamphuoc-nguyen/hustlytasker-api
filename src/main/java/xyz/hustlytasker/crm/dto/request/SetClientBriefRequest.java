package xyz.hustlytasker.crm.dto.request;

import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Replaces a project's brief (this workspace's copy — video review R3, owner answer Q1 = C). {@code brief} is rich-text HTML from the frontend's notes editor (sanitized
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

    /**
     * Video review R3 (V01 autosave) — the revision this edit was made on (0 when the workspace has no brief yet). The save
     * applies only while the stored revision is still this one; otherwise 1616 BRIEF_REVISION_CONFLICT with the current brief.
     */
    @jakarta.validation.constraints.NotNull(message = "baseRevision là bắt buộc")
    @jakarta.validation.constraints.PositiveOrZero(message = "baseRevision không hợp lệ")
    private Long baseRevision;
}
