package xyz.hustlytasker.task.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.*;

// D1 (updateTaskStatus, message #32-45). PATCH /tasks/{id}/status {status, notes, version}.
// version bắt buộc — CAS thủ công theo A4, thiếu nó thì không có gì để so sánh trong
// UPDATE ... WHERE id=? AND version=?.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateTaskStatusRequest {

    /** Spec v2 §14 "Nguồn kích hoạt": which control the person used. Same rules either way — only the history row differs. */
    public enum Via {
        /** Dropped on another column of the board. */
        DRAG,
        /** Picked in a status menu (the default when omitted). */
        MENU
    }

    @NotBlank(message = "status không được để trống")
    private String status;

    private String notes;

    // Bước 8 bước 4 (message #16, isUserDelivery): editor "nộp bài" bằng cách gửi link này CÙNG LÚC
    // chuyển status Đang thực hiện → Revision. Bắt buộc đúng transition đó (service validate), optional
    // ở mọi status khác — null nghĩa là giữ nguyên productLink hiện có, không phải xoá.
    private String productLink;

    @NotNull(message = "version không được để trống")
    private Integer version;

    /** Optional; null = MENU. Recorded as trigger DRAG or MANUAL — bulk and AI moves name their own trigger. */
    private Via via;
}
