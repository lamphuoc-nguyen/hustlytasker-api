package xyz.hustlytasker.tenant.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** PATCH semantics: a null field keeps its current value. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateWorkspaceSettingsRequest {

    private Boolean extendedEditorPermissions;

    private Boolean supervisorReviewEveryRound;
}
