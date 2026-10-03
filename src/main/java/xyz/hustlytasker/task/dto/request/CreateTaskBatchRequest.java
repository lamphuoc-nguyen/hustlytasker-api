package xyz.hustlytasker.task.dto.request;

import xyz.hustlytasker.task.entity.TaskKind;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotEmpty;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

// B2 (Velox batch, message #15-22). skipInvalid: false = 1 row lỗi làm fail cả batch;
// true = bỏ qua row hỏng, báo lại trong TaskBatchResultResponse.skipped.
// ⚠️ Nhắc lại từ checklist B2: verifyWorkspaceAccess phải chạy TRƯỚC khi validate bất kỳ row nào —
// diagram gốc đặt sai thứ tự (guard sau khi đã lộ "editor X có tồn tại trong workspace không" qua
// lỗi validate), đừng dịch nguyên theo message #19.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateTaskBatchRequest {

    @NotEmpty(message = "Batch phải có ít nhất 1 row")
    @Valid
    private List<Row> rows;

    // OC D7 (OPEN_ITEMS N30 (b)): Boolean, không phải boolean — Jackson bind qua constructor all-args, trường vắng thành null và
    // null vào boolean là HttpMessageNotReadable ⇒ 400 lỗi chung cho một trường TUỲ CHỌN. Reader coi null như false
    // (Boolean.TRUE.equals). Builder giữ mặc định false cho caller Java (ScanFolderServiceImpl).
    @Builder.Default
    private Boolean skipInvalid = false;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Row {

        @NotBlank(message = "Title is required")
        // Cùng trần 500 ký tự với CreateTaskRequest — 2 đường tạo Task không được có 2 giới hạn khác nhau.
        @Size(max = 500, message = "Title tối đa 500 ký tự")
        private String title;

        private Integer clientId;

        private String assigneeId;

        private LocalDateTime deadline;

        private String type;

        // VX-D26 — null = MEDIA, as on the single-task path.
        private TaskKind kind;

        private BigDecimal value;

        private BigDecimal jobPriceUSD;

        private BigDecimal wageVND;

        private BigDecimal exchangeRate;

        // The bulk form's shared note and links, copied onto every row — same caps as CreateTaskRequest. The packed
        // resource links (raw, B-roll, submission, references) go through the bulk links route, which owns that format.
        @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
        private String notesVi;

        @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
        private String notesEn;

        private String collectFilesLink;
    }
}
