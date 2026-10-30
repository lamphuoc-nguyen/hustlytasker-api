package xyz.hustlytasker.task.dto.request;

import xyz.hustlytasker.task.entity.TaskKind;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotEmpty;
import lombok.*;

import java.math.BigDecimal;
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

        /** FULL (default), MINIMAL, or an explicit array of property keys. */
        private Object propertySet;
        private java.util.List<xyz.hustlytasker.task.resource.TaskResourceService.Input> resourceItems;

        private Integer clientId;

        private String assigneeId;

        // QA VQ-16 — same field and rule as CreateTaskRequest.managerId (1595 when skipInvalid is false; a skipped row
        // otherwise). Absent or blank = the creator ([ADD-11] a).
        private String managerId;

        // Payroll period round A — same field and rule as CreateTaskRequest.payrollPeriodId (1603/1604 when skipInvalid is
        // false; a skipped row otherwise). Absent or blank = the workspace's newest OPEN period.
        private String payrollPeriodId;

        /**
         * V108 (deadline time zones) — see API-CONTRACT (QA-OUTPUT/deadline-timezone): ISO-8601 with an offset or Z
         * ({@code "2026-10-29T11:00:00Z"}, {@code "2026-10-29T18:00:00+07:00"}); a value WITHOUT an offset is the old format and
         * is read the old way (Vietnam wall time, {@code T00:00:00} = the whole day). Read by {@code TaskDeadlines.parse}.
         */
        private String deadline;

        /** V108 — an all-day deadline by its date ({@code "2026-10-29"}), instead of {@link #deadline}. */
        private String deadlineDate;

        /** V108 — true = the whole day; with {@link #deadlineDate} it may be omitted. */
        private Boolean deadlineAllDay;

        /** V108 — IANA zone the deadline is set in ("Europe/London"); default the caller's own zone (Vietnam when unset). */
        private String deadlineTimeZone;

        private String type;

        // VX-D26 — null = MEDIA, as on the single-task path.
        private TaskKind kind;

        private BigDecimal value;

        private BigDecimal jobPriceUSD;

        private BigDecimal wageVND;

        private BigDecimal exchangeRate;

        // QA VQ-16: every field of CreateTaskRequest, mapped by the SAME server code (TaskCreateMapper) — the single and
        // the batch path can no longer drop different fields. Same caps as CreateTaskRequest. No fileLink: the Delivery
        // folder is empty at creation ([ADD-02] b).
        private String references;

        private String resources;

        @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
        private String notesVi;

        @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
        private String notesEn;

        private String collectFilesLink;

        // The resource links, packed inside the batch's transaction (all-or-nothing) — see CreateTaskRequest.links.
        @Valid
        private BulkTaskLinks links;

        // Video review R1 (V08) — same field and rule as CreateTaskRequest.projectFolderId (1363/1366 when skipInvalid is
        // false; a skipped row otherwise), written in the batch's transaction.
        private String projectFolderId;

        // Bulk-create currency: the price in the client's own currency and the editor's pay in theirs — the Pricing cell's
        // fields (UpdateTaskPricingRequest), converted by the server at its current rate (TaskPricingConversion); the caller
        // never sends a rate. Absent = jobPriceUSD/wageVND/value/exchangeRate apply as before. Sent with any of those = a
        // refused row. No annotations: checked in validateRow (same rules as CreateTaskRequest), so skipInvalid keeps
        // working (the F04-11 pattern) — 1511 for a currency, 1134 otherwise, or a skipped row with the reason.
        /** VND, USD, AUD, CAD, SGD, HKD, NZD, EUR, GBP or CNY (any case); absent = USD. */
        private String clientCurrency;

        private BigDecimal clientPrice;

        /** Same list; absent = VND. */
        private String editorCurrency;

        private BigDecimal editorAmount;
    }
}
