package xyz.hustlytasker.crm.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * V60 — where a project stands on the Project Level View: IN_PROGRESS, IN_REVISIONS, CLIENT_APPROVAL, DONE or
 * ARCHIVED; {@code null} clears it back to "read from the tasks". The value is checked in the service.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetClientStageRequest {
    private String stage;
}
