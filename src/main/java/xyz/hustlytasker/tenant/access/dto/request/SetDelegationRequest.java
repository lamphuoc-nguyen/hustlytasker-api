package xyz.hustlytasker.tenant.access.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * {@code PUT /workspaces/{ws}/members/{userId}/delegation} — creates the Supervisor's active delegation or edits it in place.
 * {@code clientIds} only with {@code maxMode = PROJECTS}; {@code editorUserIds} only when {@code allEditors} is false.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetDelegationRequest {
    private List<String> allowedPermissions;
    private String maxMode;
    private List<Integer> clientIds;
    private Boolean allEditors;
    private List<String> editorUserIds;
}
