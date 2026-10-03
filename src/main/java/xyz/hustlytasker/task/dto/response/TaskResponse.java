package xyz.hustlytasker.task.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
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
    private String title;
    private LocalDateTime deadline;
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
    private String type;
    private TaskKind kind;
    private String references;
    private String resources;
    private String notesVi;
    private String notesEn;
    private String fileLink;
    private String assigneeId;
    private String productLink;
    private Boolean isPenalized;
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
    private String clientFeedback;
    private String clientReview;
    private LocalDateTime clientReviewedAt;
    /** VX-R02 — the team opened client downloads for this task (only decides anything under the MANUAL policy). */
    private boolean clientDownloadGranted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static TaskResponse fromEntity(Task task) {
        return TaskResponse.builder()
                .id(task.getId())
                .title(task.getTitle())
                .deadline(task.getDeadline())
                .value(task.getValue())
                .status(task.getStatus())
                .statusGroup(statusGroupOf(task.getStatus()))
                .pendingPay(TaskStatusCatalog.pendingPay(task.getStatus()))
                .type(task.getType())
                .kind(task.getKind())
                .references(task.getReferences())
                .resources(task.getResources())
                .notesVi(task.getNotesVi())
                .notesEn(task.getNotesEn())
                .fileLink(task.getFileLink())
                .assigneeId(task.getAssigneeId())
                .productLink(task.getProductLink())
                .isPenalized(task.getIsPenalized())
                .exchangeRate(task.getExchangeRate())
                .jobPriceUSD(task.getJobPriceUSD())
                .clientCurrency(task.getClientCurrency())
                .clientPrice(task.getClientPrice() != null ? task.getClientPrice() : task.getJobPriceUSD())
                .editorCurrency(task.getEditorCurrency())
                .editorAmount(task.getEditorAmount() != null ? task.getEditorAmount() : task.getWageVND())
                .profitVND(task.getProfitVND())
                .wageVND(task.getWageVND())
                .clientId(task.getClientId())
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
