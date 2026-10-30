package xyz.hustlytasker.task.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

// 43 cột đối chiếu trực tiếp với V1__baseline.sql:1515-1558 (nguồn Flyway, không phải checklist) —
// checklist F04_TASK_LIFECYCLE_CHECKLIST.md ghi 44, chưa tìm ra cột lệch; chạy `\d "Task"` trên DB
// thật trước khi tin tuyệt đối, đúng bài học Notification/LoginAttempt thiếu cột (F01/F03).
@Entity
@Table(name = "\"Task\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Task extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "title", nullable = false, columnDefinition = "text")
    private String title;

    /**
     * V108 (deadline time zones) — the DUE MOMENT as a UTC wall time, like every other moment of the schema ({@code createdAt},
     * {@code completedAt}...): "is it due?" is one comparison with {@code TaskDeadlines.now(clock)}. Never a Vietnam wall time
     * any more. How it was set is in {@link #deadlineAllDay} and {@link #deadlineTimeZone}; write all three through
     * {@code TaskDeadlines.apply}.
     */
    @Column(name = "deadline")
    private LocalDateTime deadline;

    /**
     * V108 — the deadline is the whole calendar day in {@link #deadlineTimeZone}: {@link #deadline} is then 23:59:59 of that
     * local day, as UTC. Meaningless while {@link #deadline} is null (kept as it was, so a completed task's
     * {@code deadlineAtCompletion} can still be read in its zone).
     */
    @Builder.Default
    @Column(name = "\"deadlineAllDay\"", nullable = false)
    private Boolean deadlineAllDay = false;

    /** V108 — IANA zone of whoever set the deadline; null reads as {@code TaskDeadlines.ZONE} (Asia/Ho_Chi_Minh). */
    @Column(name = "\"deadlineTimeZone\"", columnDefinition = "text")
    private String deadlineTimeZone;

    @Builder.Default
    @Column(name = "value", nullable = false, precision = 65, scale = 30)
    private BigDecimal value = BigDecimal.ZERO;

    // KHÔNG set default ở đây dù DB có DEFAULT 'Đang thực hiện' — Phát hiện #3 (checklist §2):
    // status khởi tạo thật sự phụ thuộc có/không assignee (edge10/edge11), phải set tường minh ở service.
    // Validate/so sánh giá trị này phải luôn đi qua TaskStatusCatalog (A2) — không string literal rải rác.
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private String status;

    @Builder.Default
    @Column(name = "type", nullable = false, columnDefinition = "text")
    private String type = "Short form";

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "\"propertySet\"", columnDefinition = "text[]", updatable = false)
    private String[] propertySet;

    @Column(name = "\"propertySetOrigin\"", updatable = false)
    private String propertySetOrigin;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @org.hibernate.annotations.Formula("task_property_catalog(\"profileId\", \"clientId\")")
    private String[] legacyPropertyCatalog;

    // V38 (VX-D26) — media / document / parent deliverable, chosen at creation.
    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, columnDefinition = "text", updatable = false)
    private TaskKind kind = TaskKind.MEDIA;

    // V38 — a DOCUMENT task's text, with its own compare-and-set counter (see the migration). Written only through
    // TaskRepository.casSaveDocument: `updatable = false` keeps every whole-entity save (status, assignee...) made from
    // a copy loaded before an autosave from writing the older text back.
    @Column(name = "document", columnDefinition = "text", updatable = false)
    private String document;

    @Builder.Default
    @Column(name = "\"documentVersion\"", nullable = false, updatable = false)
    private Integer documentVersion = 0;

    @Column(name = "\"documentUpdatedAt\"", updatable = false)
    private LocalDateTime documentUpdatedAt;

    @Column(name = "\"documentUpdatedById\"", columnDefinition = "text", updatable = false)
    private String documentUpdatedById;

    @Column(name = "\"references\"", columnDefinition = "text")
    private String references;

    @Column(name = "resources", columnDefinition = "text")
    private String resources;

    @Column(name = "notes_vi", columnDefinition = "text")
    private String notesVi;

    @Column(name = "notes_en", columnDefinition = "text")
    private String notesEn;

    @Column(name = "\"fileLink\"", columnDefinition = "text")
    private String fileLink;

    @Column(name = "\"assigneeId\"", columnDefinition = "text")
    private String assigneeId;

    @Column(name = "\"productLink\"", columnDefinition = "text")
    private String productLink;

    /** V69 (spec v2 §9.4) — who wrote {@link #productLink}; see {@link ProductLinkSource}. Null = before V69. */
    @Enumerated(EnumType.STRING)
    @Column(name = "\"productLinkSource\"", columnDefinition = "text")
    private ProductLinkSource productLinkSource;

    // Round E (owner decision 2026-10-13): the legacy penalty flag "isPenalized" is gone — V86 drops the column.

    @Builder.Default
    @Column(name = "\"exchangeRate\"", precision = 65, scale = 30)
    private BigDecimal exchangeRate = new BigDecimal("25300");

    // B5: giá khách — chỉ admin thấy. Mask ở TaskFieldMasker trước khi trả ra mọi response.
    @Builder.Default
    @Column(name = "\"jobPriceUSD\"", precision = 65, scale = 30)
    private BigDecimal jobPriceUSD = BigDecimal.ZERO;

    // B5: cùng loại field-level auth với jobPriceUSD — chỉ admin thấy.
    // D7 (F14 Giai đoạn E): công thức = jobPriceUSD * exchangeRate - wageVND, viết bởi
    // TaskProfitCalculator ở mọi write path (createTask/updateTask/createTaskBatch/workspace rollover copy).
    @Builder.Default
    @Column(name = "\"profitVND\"", precision = 65, scale = 30)
    private BigDecimal profitVND = BigDecimal.ZERO;

    @Builder.Default
    @Column(name = "\"wageVND\"", precision = 65, scale = 30)
    private BigDecimal wageVND = BigDecimal.ZERO;

    // V63 — the currency the client is billed in (common.fx.BillingCurrency) and the price in it. jobPriceUSD stays the
    // same price in US dollars, which is what every report reads. B5: clientPrice is masked like jobPriceUSD.
    @Builder.Default
    @Column(name = "\"clientCurrency\"", nullable = false)
    private String clientCurrency = "USD";

    @Column(name = "\"clientPrice\"", precision = 65, scale = 30)
    private BigDecimal clientPrice;

    // V64 — the currency the editor is paid in and the pay in it. value/wageVND stay the pay in VND (payroll counts
    // them), converted when the pay is agreed in another currency. Masked like wageVND.
    @Builder.Default
    @Column(name = "\"editorCurrency\"", nullable = false)
    private String editorCurrency = "VND";

    @Column(name = "\"editorAmount\"", precision = 65, scale = 30)
    private BigDecimal editorAmount;

    // A5: hoãn có chủ đích — map nhưng không set ở bất kỳ code path F04 nào (Project chưa có entity).
    @Column(name = "\"projectId\"")
    private Integer projectId;

    // A5: NGOẠI LỆ không hoãn được — phải validate qua module client (Client.id là Integer, khác
    // mọi FK khác của Task vốn là text/UUID).
    @Column(name = "\"clientId\"")
    private Integer clientId;

    // V32 — the project subfolder this task is filed in (Velox "Folders" view); null = at the project's top level.
    @Column(name = "\"projectFolderId\"", columnDefinition = "text")
    private String projectFolderId;

    @Column(name = "\"collectFilesLink\"", columnDefinition = "text")
    private String collectFilesLink;

    // A5: hoãn có chủ đích — Agency chưa có entity.
    @Column(name = "\"assignedAgencyId\"", columnDefinition = "text")
    private String assignedAgencyId;

    // A4: CAS thủ công, KHÔNG dùng @jakarta.persistence.Version — annotation đó sẽ khiến Hibernate
    // tự ý can thiệp lock trên MỌI save(), xung đột với query CAS (UPDATE ... WHERE id=? AND version=?)
    // tự viết ở repository. Mọi câu update Task phải tự tăng field này bằng tay.
    @Builder.Default
    @Column(name = "version", nullable = false)
    private Integer version = 0;

    // A5: hoãn có chủ đích — Invoice chưa có entity.
    @Column(name = "\"invoiceId\"", columnDefinition = "text")
    private String invoiceId;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "\"invoiceStatus\"", nullable = false)
    private InvoiceTaskStatus invoiceStatus = InvoiceTaskStatus.UNBILLED;

    @Builder.Default
    @Column(name = "\"isArchived\"", nullable = false)
    private Boolean isArchived = false;

    @Column(name = "\"workspaceId\"", columnDefinition = "text")
    private String workspaceId;

    // A5: hoãn có chủ đích — luồng client-portal chưa build.
    @Column(name = "\"clientUserId\"", columnDefinition = "text")
    private String clientUserId;

    @Column(name = "\"frameNote\"", columnDefinition = "text")
    private String frameNote;

    @Column(name = "\"framePassword\"", columnDefinition = "text")
    private String framePassword;

    @Column(name = "\"frameUsername\"", columnDefinition = "text")
    private String frameUsername;

    @Column(name = "\"submissionFolder\"", columnDefinition = "text")
    private String submissionFolder;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "\"claimSource\"", nullable = false)
    private ClaimSource claimSource = ClaimSource.ADMIN;

    @Column(name = "\"claimedAt\"")
    private LocalDateTime claimedAt;

    @Column(name = "duration", columnDefinition = "text")
    private String duration;

    @Column(name = "\"assignedById\"", columnDefinition = "text")
    private String assignedById;

    /**
     * V76 (QA VQ-16, catalogue [ADD-11]) — the Manager the creator picked (an OWNER/ADMIN of the workspace when picked).
     * Not {@link #assignedById} (the assigner, rewritten by assign and cleared by claim/return/unassign): no assignment CAS
     * touches this column; only create and the admin task update write it. Read through {@code TaskManagerResolver}.
     */
    @Column(name = "\"managerId\"", columnDefinition = "text")
    private String managerId;

    /**
     * V80 (payroll period round A, KE-HOACH-KY-LUONG §2.2/§4.4) — the {@code PayrollPeriod} this task is paid (and billed) in;
     * null = "Tasks without a period". Set on INSERT (creation default: the workspace's newest OPEN period) and afterwards
     * ONLY by {@code TaskRepository.casSetPayrollPeriod} / the bulk period updates — {@code updatable = false}, so a stale
     * whole-entity save can never move a task back into a period (the JPQL updates are not affected by the flag).
     * Never part of {@code casUpdateDetails}. Not money: never masked.
     */
    @Column(name = "\"payrollPeriodId\"", columnDefinition = "text", updatable = false)
    private String payrollPeriodId;

    @Column(name = "\"clientFeedback\"", columnDefinition = "text")
    private String clientFeedback;

    /** VX-R02 (V52) — under the MANUAL download policy, the team opened downloads of this task for the client. */
    @Builder.Default
    @Column(name = "\"clientDownloadGranted\"", nullable = false)
    private boolean clientDownloadGranted = false;

    @Column(name = "\"clientDownloadGrantedAt\"")
    private LocalDateTime clientDownloadGrantedAt;

    @Column(name = "\"clientDownloadGrantedById\"", columnDefinition = "text")
    private String clientDownloadGrantedById;

    @Column(name = "\"clientReview\"", columnDefinition = "text")
    private String clientReview;

    @Column(name = "\"clientReviewedAt\"")
    private LocalDateTime clientReviewedAt;

    /**
     * V101 (UX core-flow B4r) — the note typed with the latest guided Submit, or with the editor's own delivery move (In
     * progress → Revision, or into Submitted for review), when, and by whom. A Submit without a note clears all three,
     * so an old note never reads as current. Written ONLY by {@code TaskRepository.setSubmitNote} in the move's transaction
     * (a whole-entity save must never move it — hence not updatable here). Staff payload only; the portal never maps it.
     */
    @Column(name = "\"submitNote\"", columnDefinition = "text", updatable = false)
    private String submitNote;

    @Column(name = "\"submitNoteAt\"", updatable = false)
    private LocalDateTime submitNoteAt;

    @Column(name = "\"submitNoteById\"", columnDefinition = "text", updatable = false)
    private String submitNoteById;

    /**
     * V48 (VX-E17) — when the task last became "Hoàn tất", and the due date it had at that moment (completing clears
     * {@code deadline}). Written ONLY by the database trigger {@code Task_stamp_completion}, on every path that completes
     * or reopens a task — never by the app, so a stale whole-entity save can't overwrite them.
     */
    @Column(name = "\"completedAt\"", insertable = false, updatable = false)
    private LocalDateTime completedAt;

    @Column(name = "\"deadlineAtCompletion\"", insertable = false, updatable = false)
    private LocalDateTime deadlineAtCompletion;

    /**
     * V72 (spec v2 T5) — when the task entered its current status. Stamped by the trigger {@code Task_stamp_status_changed}
     * on every real status change, whatever the path; never updated by the app (a stale whole-entity save must not move
     * it). Insertable only so a rollover copy can carry its source's entry time (a new month is not a new entry); left
     * null on insert, the trigger stamps the insert time. Read by {@code TaskIdleReminderScheduler}.
     */
    @Column(name = "\"statusChangedAt\"", updatable = false)
    private LocalDateTime statusChangedAt;

    /**
     * V72 (T5f) — the {@link #statusChangedAt} of the entry already reminded about (the dedupe stamp). Written only by the
     * reminder's conditional UPDATE ({@code TaskIdleReminderRepository.claim}); insertable for the rollover copy, like
     * {@link #statusChangedAt}.
     */
    @Column(name = "\"idleRemindedForStatusAt\"", updatable = false)
    private LocalDateTime idleRemindedForStatusAt;

    // A5: hoãn có chủ đích — ERD ghi rõ "legacy Stream experiment, luôn null".
    @Column(name = "\"currentVersionId\"", columnDefinition = "text")
    private String currentVersionId;
}
