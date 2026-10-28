package xyz.hustlytasker.task.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * "Duplicate task" ({@code POST /workspaces/{ws}/tasks/{taskId}/duplicate}) — every field optional. The copy is a new task
 * made by the create path; {@link Include} says which groups of the source it carries. Absent {@code include} = the
 * defaults (everything except the assignee); a key absent inside a sent {@code include} = that key's default too. Unknown
 * keys are ignored.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonIgnoreProperties(ignoreUnknown = true)
public class DuplicateTaskRequest {

    /** Trimmed; absent or blank = "Copy of " + the source's title, cut to the create limit (500). */
    @Size(max = 500, message = "Title tối đa 500 ký tự")
    private String title;

    private Include include;

    /**
     * The same idempotency as MCP {@code create_task}: one key per click, kept when the request is sent again — the second
     * call answers the task the first one made (or 1421 while the first is still running). Absent = no protection.
     */
    @Pattern(regexp = "^[A-Za-z0-9._:-]{1,64}$", message = "idempotencyKey chỉ gồm chữ, số và . _ : - (tối đa 64 ký tự)")
    private String idempotencyKey;

    /** What to carry over. Null = that group's default: true for every group except {@code assignee} (false). */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Include {
        private Boolean notes;
        private Boolean links;
        private Boolean files;
        private Boolean tags;
        private Boolean properties;
        private Boolean type;
        private Boolean deadline;
        private Boolean manager;
        private Boolean assignee;
        private Boolean clientPrice;
        private Boolean editorPay;
        private Boolean payrollPeriod;
        private Boolean document;
    }
}
