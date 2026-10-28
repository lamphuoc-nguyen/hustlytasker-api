package xyz.hustlytasker.task.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.ProductLinkSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.math.BigDecimal;
import java.time.LocalDateTime;

// B5 (bảo mật, dễ bỏ sót nhất cả feature): jobPriceUSD/profitVND chỉ admin thấy. fromEntity() KHÔNG
// tự mask — nó map đầy đủ 1-1 với entity. Việc null hoá 2 field này cho caller không phải admin là
// việc của TaskFieldMasker (util, người dùng tự viết ở Giai đoạn D/G), gọi SAU khi build response
// này, ở MỌI đường trả Task ra ngoài (chi tiết, danh sách, batch result, mọi mutation response).
// Quên gọi TaskFieldMasker ở 1 đường là lộ giá khách — xem bảng rule×path G2 trong checklist.
@Data
@Builder
public class TaskResponse {
    private String id;
    private java.util.List<String> propertySet;
    private String propertySetOrigin;
    private String title;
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
    private BigDecimal value;
    private String status;
    /** Spec v2 §4 — {@link TaskStatusCatalog.StatusGroup} name of {@code status}; {@code null} for an unknown status. */
    private String statusGroup;
    /**
     * Spec v2 §4/Q4 — whether {@code status} counts toward the editor's pending pay ({@code TaskStatusCatalog.pendingPay}, the
     * same set payroll sums). False for Quá hạn on purpose, so the screen can say "Task quá hạn chưa tính vào lương chờ"
     * instead of the editor noticing a smaller number.
     */
    private Boolean pendingPay;
    /**
     * Spec v2 §9.6/§13 — the task is late ({@code TaskDeadlines.isOverdue}): Quá hạn, or — while switch C3 is on — a
     * production task with an editor or a review-group task (Revision, A2–A7: D2, a flag only, status and pay unchanged)
     * whose due instant has passed. Staff only; the client portal never maps this response.
     */
    private boolean overdue;
    /**
     * Spec v2 §9.6/AC26 — the due instant has passed, whatever the status or switch. The FE asks for a new deadline before
     * moving such a task back to production (otherwise the next hourly sweep marks it Quá hạn).
     */
    private boolean deadlinePassed;
    private String type;
    private TaskKind kind;
    private String references;
    private String resources;
    private java.util.List<xyz.hustlytasker.task.resource.TaskResourceService.Item> resourceItems;
    private String notesVi;
    private String notesEn;
    private String fileLink;
    private String assigneeId;
    private String productLink;
    /**
     * UX core-flow B4r — who wrote {@code productLink} ({@code Task.productLinkSource}, V69): {@code EDITOR} (the editor's
     * own submit by link — internal; the send replaces it with the review link), {@code MANAGER} (typed by an admin/owner;
     * the send keeps it and the client sees it), {@code REVIEW_LINK} (the send wrote the task's {@code /r/} link), or
     * {@code null} (no link, or a link from before V69). Staff payload only.
     */
    private ProductLinkSource productLinkSource;
    /**
     * UX core-flow B4r (V101) — the note typed with the latest guided Submit or the editor's own delivery move, when (server
     * wall time, like every timestamp here) and by whom (a user id). All null when that submit carried no note, or before
     * any. Not money: never masked; readable by whoever may read the task.
     */
    private String submitNote;
    private LocalDateTime submitNoteAt;
    private String submitNoteById;
    // Round A2 (owner Q3, 2026-10-12): no "isPenalized" any more — penalty points are out of the system; round E's V86 drops
    // the Task column (owner decision 2026-10-13).
    private BigDecimal exchangeRate;
    private BigDecimal jobPriceUSD;
    private BigDecimal profitVND;
    private BigDecimal wageVND;
    /** V63: the currency the client is billed in, and the price in it (masked like jobPriceUSD). */
    private String clientCurrency;
    private BigDecimal clientPrice;
    /** V64: the currency the editor is paid in and the pay in it (masked like wageVND). */
    private String editorCurrency;
    private BigDecimal editorAmount;
    private Integer clientId;
    private String projectFolderId;
    private String collectFilesLink;
    private Integer version;
    private InvoiceTaskStatus invoiceStatus;
    private Boolean isArchived;
    private String workspaceId;
    private String frameNote;
    private String framePassword;
    private String frameUsername;
    private String submissionFolder;
    private String profileId;
    private ClaimSource claimSource;
    private LocalDateTime claimedAt;
    private String duration;
    private String assignedById;
    /** V76 (QA VQ-16) — the Manager picked for the task; null = none (the manager rule then falls back, §3). */
    private String managerId;
    /**
     * UX core-flow D13 — {@code assigneeId} is set and that person is no longer a member of this task's folder (removed from
     * the folder, or from the agency). The task keeps them (no return to the queue); this only says so. Read from membership
     * as it is now ({@code task.util.TaskPeople}); a locked account still a member is not removed. Never null.
     */
    private boolean assigneeRemoved;
    /** D13 — {@link RemovedFrom#AGENCY} or {@link RemovedFrom#FOLDER}; null unless {@link #assigneeRemoved}. */
    private RemovedFrom assigneeRemovedFrom;
    /**
     * D13 — the removed assignee's name (display name, else username), since the folder's member list no longer carries
     * it; null unless {@link #assigneeRemoved} (a member's name still comes from the member list).
     */
    private String assigneeRemovedName;
    /** D13 — the same marker for {@code managerId}. Never null. */
    private boolean managerRemoved;
    /** D13 — null unless {@link #managerRemoved}. */
    private RemovedFrom managerRemovedFrom;
    /** D13 — null unless {@link #managerRemoved}. */
    private String managerRemovedName;
    /**
     * Payroll period round A (§4.4) — the payroll period the task is paid and billed in; null = "Tasks without a period". Not
     * money: never masked. Changed by OWNER/ADMIN only (PATCH /tasks/{id} {@code payrollPeriodId}, bulk/period).
     */
    private String payrollPeriodId;
    private String clientFeedback;
    private String clientReview;
    private LocalDateTime clientReviewedAt;
    /** VX-R02 — the team opened client downloads for this task (only decides anything under the MANUAL policy). */
    private boolean clientDownloadGranted;
    /**
     * Start gate (V102, CONTRACT 2026-10-28) — true when the caller is the task's assigned editor, the workspace requires
     * Start before editors see a task, and the task is not started yet: this payload then carries only identity, status,
     * people, dates and version ({@code task.util.StartGate}); every content field is null/empty. False for everyone else.
     */
    private boolean contentLocked;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /**
     * The flags as of now (UTC, the deadlines' frame — {@link TaskDeadlines#now}), assuming switch C3 off
     * (its default since V70, owner decision 2026-10-04: only Quá hạn is flagged). Paths that know the workspace re-apply
     * them with the real switch ({@code TaskDeadlineFlags}); see {@link #fromEntity(Task, LocalDateTime, boolean)}.
     */
    public static TaskResponse fromEntity(Task task) {
        return fromEntity(task, TaskDeadlines.now(java.time.Clock.systemUTC()), false);
    }

    /** {@code now} and the workspace's C3 decide {@code overdue}/{@code deadlinePassed} (TaskDeadlines, the one rule). */
    public static TaskResponse fromEntity(Task task, LocalDateTime now, boolean c3) {
        return TaskResponse.builder()
                .id(task.getId())
                .propertySet(xyz.hustlytasker.task.util.TaskProperties.effective(task))
                .propertySetOrigin(task.getPropertySetOrigin())
                .title(task.getTitle())
                .deadline(TaskDeadlines.instant(task.getDeadline()))
                .deadlineAllDay(TaskDeadlines.Value.of(task) != null && TaskDeadlines.Value.of(task).allDay())
                .deadlineTimeZone(TaskDeadlines.Value.of(task) == null ? null : TaskDeadlines.Value.of(task).timeZone())
                .deadlineDate(TaskDeadlines.Value.of(task) == null ? null : TaskDeadlines.Value.of(task).date())
                .value(task.getValue())
                .status(task.getStatus())
                .statusGroup(statusGroupOf(task.getStatus()))
                .pendingPay(TaskStatusCatalog.pendingPay(task.getStatus()))
                .overdue(TaskDeadlines.isOverdue(task.getStatus(), task.getDeadline(), now, c3))
                .deadlinePassed(TaskDeadlines.deadlinePassed(task.getDeadline(), now))
                .type(task.getType())
                .kind(task.getKind())
                .references(task.getReferences())
                .resources(task.getResources())
                .notesVi(task.getNotesVi())
                .notesEn(task.getNotesEn())
                .fileLink(task.getFileLink())
                .assigneeId(task.getAssigneeId())
                .productLink(task.getProductLink())
                .productLinkSource(task.getProductLinkSource())
                .submitNote(task.getSubmitNote())
                .submitNoteAt(task.getSubmitNoteAt())
                .submitNoteById(task.getSubmitNoteById())
                .exchangeRate(task.getExchangeRate())
                .jobPriceUSD(task.getJobPriceUSD())
                .clientCurrency(task.getClientCurrency())
                .clientPrice(task.getClientPrice() != null ? task.getClientPrice() : task.getJobPriceUSD())
                .editorCurrency(task.getEditorCurrency())
                .editorAmount(task.getEditorAmount() != null ? task.getEditorAmount() : task.getWageVND())
                .profitVND(task.getProfitVND())
                .wageVND(task.getWageVND())
                .clientId(task.getClientId())
                .projectFolderId(task.getProjectFolderId())
                .collectFilesLink(task.getCollectFilesLink())
                .version(task.getVersion())
                .invoiceStatus(task.getInvoiceStatus())
                .isArchived(task.getIsArchived())
                .workspaceId(task.getWorkspaceId())
                .frameNote(task.getFrameNote())
                .framePassword(task.getFramePassword())
                .frameUsername(task.getFrameUsername())
                .submissionFolder(task.getSubmissionFolder())
                .profileId(task.getProfileId())
                .claimSource(task.getClaimSource())
                .claimedAt(task.getClaimedAt())
                .duration(task.getDuration())
                .assignedById(task.getAssignedById())
                .managerId(task.getManagerId())
                .payrollPeriodId(task.getPayrollPeriodId())
                .clientFeedback(task.getClientFeedback())
                .clientReview(task.getClientReview())
                .clientDownloadGranted(task.isClientDownloadGranted())
                .clientReviewedAt(task.getClientReviewedAt())
                .createdAt(task.getCreatedAt())
                .updatedAt(task.getUpdatedAt())
                .build();
    }

    static String statusGroupOf(String status) {
        TaskStatusCatalog.StatusGroup group = TaskStatusCatalog.groupOf(status);
        return group != null ? group.name() : null;
    }
}
