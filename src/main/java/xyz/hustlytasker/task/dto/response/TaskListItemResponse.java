package xyz.hustlytasker.task.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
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
    private String title;
    private String status;
    /** Spec v2 §4 status group, same as {@link TaskResponse#getStatusGroup()}. */
    private String statusGroup;
    /** Spec v2 §4/Q4 — counts toward pending pay; same as {@link TaskResponse#getPendingPay()}. */
    private Boolean pendingPay;
    private String type;
    private TaskKind kind;
    private LocalDateTime deadline;
    private String assigneeId;
    private Integer clientId;
    private String projectFolderId;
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
    private Boolean isArchived;
    private Boolean isPenalized;
    private Integer version;
    /** The RAW link out of {@code Task.resources} (see {@link TaskResourceFormat}); {@code null} when none is set. */
    private String rawFootageUrl;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static TaskListItemResponse fromEntity(Task task) {
        return TaskListItemResponse.builder()
                .id(task.getId())
                .title(task.getTitle())
                .status(task.getStatus())
                .statusGroup(TaskResponse.statusGroupOf(task.getStatus()))
                .pendingPay(TaskStatusCatalog.pendingPay(task.getStatus()))
                .type(task.getType())
                .kind(task.getKind())
                .deadline(task.getDeadline())
                .assigneeId(task.getAssigneeId())
                .clientId(task.getClientId())
                .projectFolderId(task.getProjectFolderId())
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
                .isArchived(task.getIsArchived())
                .isPenalized(task.getIsPenalized())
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
