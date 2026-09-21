package xyz.hustlytasker.hq.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.List;

/** Edit an item. A field left out stays as it is; {@code notes}/{@code assigneeId} null clears it. */
@Getter
@NoArgsConstructor
public class UpdateHqItemRequest {

    @Size(max = 200, message = "Tên item tối đa 200 ký tự")
    private String title;

    @Size(max = 5000, message = "Ghi chú tối đa 5000 ký tự")
    private String notes;

    private String assigneeId;

    /** null clears it. */
    private LocalDate dueDate;

    /** Replaces the item's "Add field" pairs; null or [] clears them. */
    @Size(max = 20, message = "Tối đa 20 trường")
    private List<@Valid FieldInput> fields;

    private boolean titleProvided;
    private boolean notesProvided;
    private boolean assigneeIdProvided;
    private boolean dueDateProvided;
    private boolean fieldsProvided;

    public record FieldInput(
            @NotBlank(message = "Tên trường không được để trống")
            @Size(max = 40, message = "Tên trường tối đa 40 ký tự")
            String label,
            @Size(max = 500, message = "Giá trị tối đa 500 ký tự")
            String value
    ) {
    }

    public void setDueDate(LocalDate dueDate) {
        this.dueDate = dueDate;
        this.dueDateProvided = true;
    }

    public void setFields(List<FieldInput> fields) {
        this.fields = fields;
        this.fieldsProvided = true;
    }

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
