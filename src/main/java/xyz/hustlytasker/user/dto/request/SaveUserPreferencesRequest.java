package xyz.hustlytasker.user.dto.request;

import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** VX-R02 — null clears the preference (back to the page's default). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SaveUserPreferencesRequest {

    @Pattern(regexp = "list|kanban|folders", message = "defaultProjectView phải là list, kanban hoặc folders")
    private String defaultProjectView;
}
