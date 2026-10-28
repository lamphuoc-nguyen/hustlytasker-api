package xyz.hustlytasker.task.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskResourceFormat;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.math.BigDecimal;
import java.time.LocalDateTime;

// Bản rút gọn của TaskResponse cho màn hình danh sách. Vẫn giữ jobPriceUSD/profitVND (không bỏ hẳn
// khỏi shape) vì B5 yêu cầu mask ở MỌI đường trả Task ra ngoài kể cả danh sách — nếu bỏ field khỏi
// đây thì TaskFieldMasker không còn gì để null hoá, thành 1 đường thoát khỏi rule mà không ai nhận ra.
@Data
@Builder
public class TaskListItemResponse {
    private String id;
    private java.util.List<String> propertySet;
    private String propertySetOrigin;
    private String title;
    private String notesEn;
    private String notesVi;
    private String fileLink;
    private java.util.List<xyz.hustlytasker.task.resource.TaskResourceService.Item> resourceItems;
    private java.util.List<TagCategoryResponse> tags;
    private String status;
    /** Spec v2 §4 status group, same as {@link TaskResponse#getStatusGroup()}. */
    private String statusGroup;
    /** Spec v2 §4/Q4 — counts toward pending pay; same as {@link TaskResponse#getPendingPay()}. */
    private Boolean pendingPay;
    /** Spec v2 §9.6/§13 — late (Quá hạn, or past due while C3 is on); same as {@link TaskResponse#isOverdue()}. */
    private boolean overdue;
    /** Spec v2 AC26 — the due instant has passed; same as {@link TaskResponse#isDeadlinePassed()}. */
    private boolean deadlinePassed;
    private String type;
    private TaskKind kind;
    /**
     * V103 (deadline time zones) — the due moment, ISO-8601 with Z ({@code "2026-10-29T11:00:00Z"}); null = no deadline.
     * An all-day deadline is 23:59:59 of {@link #deadlineDate} in {@link #deadlineTimeZone}.
     */
    private java.time.Instant deadline;
    /** V103 — the whole day {@link #deadlineDate} in {@link #deadlineTimeZone}; false when there is no deadline. */
    private boolean deadlineAllDay;
    /** V103 — IANA zone the deadline was set in ("Asia/Ho_Chi_Minh"); null when there is no deadline. */
    private String deadlineTimeZone;
    /** V103 — the deadline's calendar date in {@link #deadlineTimeZone} (THE date of an all-day deadline); null = none. */
    private java.time.LocalDate deadlineDate;
    private String assigneeId;
    /** V76 (QA VQ-16) — the Manager picked for the task; same as {@link TaskResponse#getManagerId()}. */
    private String managerId;
    /** UX core-flow D13 — same as {@link TaskResponse#isAssigneeRemoved()}. Never null. */
    private boolean assigneeRemoved;
    /** D13 — same as {@link TaskResponse#getAssigneeRemovedFrom()}; null unless {@link #assigneeRemoved}. */
    private RemovedFrom assigneeRemovedFrom;
    /** D13 — same as {@link TaskResponse#getAssigneeRemovedName()}; null unless {@link #assigneeRemoved}. */
    private String assigneeRemovedName;
    /** D13 — same as {@link TaskResponse#isManagerRemoved()}. Never null. */
    private boolean managerRemoved;
    /** D13 — null unless {@link #managerRemoved}. */
    private RemovedFrom managerRemovedFrom;
    /** D13 — null unless {@link #managerRemoved}. */
    private String managerRemovedName;
    private Integer clientId;
    private String projectFolderId;
    /** Payroll period round A (§4.4) — same as {@link TaskResponse#getPayrollPeriodId()}; null = no period. Never masked. */
    private String payrollPeriodId;
    /** The period's name (a label the owner may rename), filled for the workspace's task lists; null when no period. */
    private String payrollPeriodName;
    private String workspaceId;
    private BigDecimal jobPriceUSD;
    private BigDecimal profitVND;
    /**
     * The editor's pay for this task (VND) — the list's Pricing column. {@code wageVND}, or the legacy {@code value} it
     * was synced from on older rows. Masked like {@link TaskResponse}: the caller sees it as an admin or as the assignee.
     */
    private BigDecimal wageVND;
    /** V63: the billing currency and the client price in it (masked like jobPriceUSD); VND per US dollar used. */
    private String clientCurrency;
    private BigDecimal clientPrice;
    private BigDecimal exchangeRate;
    /** V64: the editor's pay as agreed — its currency and amount (masked like wageVND). */
    private String editorCurrency;
    private BigDecimal editorAmount;
    /**
     * W7 — the client's request for changes is still open ({@code clientReview} = CHANGES: the fix is a new cut first, whose
     * arrival clears the mark). The board and the list hold the guided "Submit for review" back by it, the same rule as
     * the task view. Only this derived flag: the raw {@code clientReview} never leaves a list response (A11, F05-F9 — the
     * marketplace list is read by every member).
     */
    private boolean clientChangesOpen;
    /**
     * UX core-flow B1 — the client's current mark is an approval ({@code clientReview} = APPROVED, given on the review link
     * or in the portal). A client's approval never moves the task (V8), so with {@code status} = Sent to client it reads
     * "approved by the client, waiting for Mark complete"; the mark also stays true once the task is Completed (read it
     * together with {@code status}). A new send resets it (AWAITING), as does a new cut while the client holds the link
     * (V7). The same kind of derived flag as {@link #clientChangesOpen}; the raw {@code clientReview} still never leaves a
     * list.
     */
    private boolean clientApproved;
    private Boolean isArchived;
    // Round A2 (owner Q3): no "isPenalized" — see TaskResponse.
    private Integer version;
    /** The RAW link out of {@code Task.resources} (see {@link TaskResourceFormat}); {@code null} when none is set. */
    private String rawFootageUrl;
    private int rawResourceCount;
    private String rawResourceLabel;
    /**
     * Start gate (V102, CONTRACT 2026-10-28) — true when the caller is the task's assigned editor, the workspace requires
     * Start before editors see a task, and the task is not started yet: this row then carries only identity, status,
     * people, dates and version ({@code task.util.StartGate}); every content field is null/empty. False for everyone else.
     */
    private boolean contentLocked;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** The flags as of now with C3 assumed off (the default) — see {@link TaskResponse#fromEntity(Task)}. */
    public static TaskListItemResponse fromEntity(Task task) {
        return fromEntity(task, TaskDeadlines.now(java.time.Clock.systemUTC()), false);
    }

    public static TaskListItemResponse fromEntity(Task task, LocalDateTime now, boolean c3) {
        return TaskListItemResponse.builder()
                .id(task.getId())
                .propertySet(xyz.hustlytasker.task.util.TaskProperties.effective(task))
                .propertySetOrigin(task.getPropertySetOrigin())
                .title(task.getTitle())
                .notesEn(task.getNotesEn())
                .notesVi(task.getNotesVi())
                .fileLink(task.getFileLink())
                .status(task.getStatus())
                .statusGroup(TaskResponse.statusGroupOf(task.getStatus()))
                .pendingPay(TaskStatusCatalog.pendingPay(task.getStatus()))
                .overdue(TaskDeadlines.isOverdue(task.getStatus(), task.getDeadline(), now, c3))
                .deadlinePassed(TaskDeadlines.deadlinePassed(task.getDeadline(), now))
                .type(task.getType())
                .kind(task.getKind())
                .deadline(TaskDeadlines.instant(task.getDeadline()))
                .deadlineAllDay(TaskDeadlines.Value.of(task) != null && TaskDeadlines.Value.of(task).allDay())
                .deadlineTimeZone(TaskDeadlines.Value.of(task) == null ? null : TaskDeadlines.Value.of(task).timeZone())
                .deadlineDate(TaskDeadlines.Value.of(task) == null ? null : TaskDeadlines.Value.of(task).date())
                .assigneeId(task.getAssigneeId())
                .managerId(task.getManagerId())
                .clientId(task.getClientId())
                .projectFolderId(task.getProjectFolderId())
                .payrollPeriodId(task.getPayrollPeriodId())
                .workspaceId(task.getWorkspaceId())
                .jobPriceUSD(task.getJobPriceUSD())
                .profitVND(task.getProfitVND())
                .wageVND(task.getWageVND() != null ? task.getWageVND() : task.getValue())
                .clientCurrency(task.getClientCurrency())
                .clientPrice(task.getClientPrice() != null ? task.getClientPrice() : task.getJobPriceUSD())
                .exchangeRate(task.getExchangeRate())
                .editorCurrency(task.getEditorCurrency())
                .editorAmount(task.getEditorAmount() != null ? task.getEditorAmount()
                        : (task.getWageVND() != null ? task.getWageVND() : task.getValue()))
                .clientChangesOpen("CHANGES".equals(task.getClientReview()))
                .clientApproved("APPROVED".equals(task.getClientReview()))
                .isArchived(task.getIsArchived())
                .version(task.getVersion())
                .rawFootageUrl(blankToNull(TaskResourceFormat.parseResources(task.getResources()).linkRaw()))
                .createdAt(task.getCreatedAt())
                .updatedAt(task.getUpdatedAt())
                .build();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
