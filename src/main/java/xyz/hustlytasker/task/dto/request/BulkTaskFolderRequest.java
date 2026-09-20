package xyz.hustlytasker.task.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.util.List;

// Velox — POST /workspaces/{ws}/tasks/bulk/folder. projectFolderId null ⇒ back to the project's top level.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BulkTaskFolderRequest {

    @NotEmpty(message = "Cần ít nhất 1 task")
    @Size(max = BulkTaskItem.MAX_ITEMS, message = "Tối đa 200 task mỗi lượt")
    @Valid
    private List<BulkTaskItem> items;

    private String projectFolderId;
}
