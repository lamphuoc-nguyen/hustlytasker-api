package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Edit an item. A field left out stays as it is; {@code notes}/{@code assigneeId} null clears it. */
@Getter
@NoArgsConstructor
public class UpdateHqItemRequest {

    @Size(max = 200, message = "Tên item tối đa 200 ký tự")
    private String title;

    @Size(max = 5000, message = "Ghi chú tối đa 5000 ký tự")
    private String notes;

    private String assigneeId;

    private boolean titleProvided;
    private boolean notesProvided;
    private boolean assigneeIdProvided;

    public void setTitle(String title) {
        this.title = title;
        this.titleProvided = true;
    }

    public void setNotes(String notes) {
        this.notes = notes;
        this.notesProvided = true;
    }

    public void setAssigneeId(String assigneeId) {
        this.assigneeId = assigneeId;
        this.assigneeIdProvided = true;
    }
}
