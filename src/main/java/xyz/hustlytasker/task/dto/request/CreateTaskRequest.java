package xyz.hustlytasker.task.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;
import xyz.hustlytasker.task.entity.TaskKind;

import java.math.BigDecimal;

// B1 (createTask, message #1-10). title bắt buộc (rỗng sau trim() -> "Title is required").
// clientId/assigneeId đều optional ở tầng request, nhưng nếu có phải validate thuộc đúng
// profile/workspace ở service (B1 bước 4) — clientId qua module client (A5), assigneeId qua
// WorkspaceMember hoặc thành viên Agency (V109: họ tự vào Workspace). status KHÔNG nằm trong request — service tự suy ra từ có/không assigneeId
// (Phát hiện #3, checklist §2).
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateTaskRequest {

    @NotBlank(message = "Title is required")
    @Size(max = 500, message = "Title tối đa 500 ký tự")
    private String title;

        /** FULL (default), MINIMAL, or an explicit array of property keys. */
        private Object propertySet;
        private java.util.List<xyz.hustlytasker.task.resource.TaskResourceService.Input> resourceItems;

    private Integer clientId;

    private String assigneeId;

    // QA VQ-16 ([ADD-11]): the Manager picked in the wizard — an active OWNER/ADMIN of the workspace, else 1595
    // TASK_MANAGER_INVALID. Absent or blank = the creator ([ADD-11] a; none only if the creator can't be one).
    private String managerId;

    // Payroll period round A (KE-HOACH-KY-LUONG §4.4): the task's payroll period — an OPEN period of this workspace, else 1603
    // (unknown / another workspace's) or 1604 (not OPEN). Absent or blank = the workspace's newest OPEN period (none open =
    // the task is created without a period and shows under "Tasks without a period").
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

    // VX-D26: media (default), document or parent deliverable — fixed once the task exists.
    private TaskKind kind;

    // F04-11: batch (validateRow) đã chặn tiền âm cho 4 field này, luồng đơn thì chưa — cùng rule,
    // phải áp cùng chỗ, không lệch giữa 2 path (đúng dạng lỗi rule × path của dự án).
    @DecimalMin(value = "0", message = "value không được âm")
    private BigDecimal value;

    @DecimalMin(value = "0", message = "jobPriceUSD không được âm")
    private BigDecimal jobPriceUSD;

    // QA R3 VQ-05: wageVND and value are ONE wage (TaskWageFigure) — send one (it sets both) or both equal, else 1601.
    @DecimalMin(value = "0", message = "wageVND không được âm")
    private BigDecimal wageVND;

    @DecimalMin(value = "0", message = "exchangeRate không được âm")
    private BigDecimal exchangeRate;

    private String references;

    private String resources;

    @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
    private String notesVi;

    @Size(max = 50_000, message = "Ghi chú tối đa 50.000 ký tự")
    private String notesEn;

    // The Delivery folder (shown as "Delivery folder" on the review page; legacy rollover resets it with productLink as a
    // delivery output). Catalogue [ADD-02] (b): it is EMPTY at creation, so this field is IGNORED — never stored. It stays
    // only so a body from an older client still binds; set the Delivery later with PATCH /tasks/{id}. The wizard's
    // "Submission" is the SUBMISSION subfield of `resources`: links.submissionFolder.
    private String fileLink;

    private String collectFilesLink;

    // QA VQ-16: the resource links, by the bulk links API's own names (linkRaw, linkBroll, submissionFolder, referenceLink,
    // scriptLink), packed into `resources`/`references` inside the create transaction by the same merge as
    // POST /tasks/bulk/update (BulkTaskLinks.mergeInto*). Merged OVER `resources`/`references` above when both are sent.
    @Valid
    private BulkTaskLinks links;

    // Video review R1 (V08): the project subfolder the task is created in — a ProjectFolder of this workspace whose project is
    // the task's clientId (else 1363 / 1366), written inside the create transaction. Absent or blank = the project's top level.
    private String projectFolderId;

    // Bulk-create currency: the price in the client's own currency and the editor's pay in theirs — the Pricing cell's
    // fields (UpdateTaskPricingRequest), converted by the server at its current rate (TaskPricingConversion); the caller
    // never sends a rate. Absent = jobPriceUSD/wageVND/value/exchangeRate apply as before. Sent with any of those = 400.
    /** VND, USD, AUD, CAD, SGD, HKD, NZD, EUR, GBP or CNY (any case); absent = USD. Unknown or blank = 1511. */
    private String clientCurrency;

    @DecimalMin(value = "0", message = "clientPrice không được âm")
    @Digits(integer = 15, fraction = 2, message = "clientPrice tối đa 15 chữ số phần nguyên và 2 chữ số thập phân")
    private BigDecimal clientPrice;

    /** Same list; absent = VND. */
    private String editorCurrency;

    @DecimalMin(value = "0", message = "editorAmount không được âm")
    @Digits(integer = 15, fraction = 2, message = "editorAmount tối đa 15 chữ số phần nguyên và 2 chữ số thập phân")
    private BigDecimal editorAmount;
}
