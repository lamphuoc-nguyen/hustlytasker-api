package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static xyz.hustlytasker.payroll.util.PayrollAmounts.clean;

/**
 * One {@code PayrollPeriodItem}: a task snapshotted at Lock ({@code kind = TASK}) or an admin adjustment
 * ({@code kind = ADJUSTMENT}, with {@code reason} and, when it makes up for a snapshotted task, {@code sourceItemId}).
 * {@code valueVnd} is dong (negative possible for an adjustment). Names are as they were when the row was written.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollPeriodItemResponse {

    private String id;
    private String payrollPeriodId;
    /** Name of {@code payrollPeriodId} when the read knows it (e.g. the adjustment shown next to a discrepancy). */
    private String periodName;
    /** TASK or ADJUSTMENT. */
    private String kind;
    private String taskId;
    private String assigneeId;
    private BigDecimal valueVnd;
    private String editorCurrency;
    private BigDecimal editorAmount;
    private String title;
    private Integer clientId;
    private String clientName;
    private String brandName;
    private String projectName;
    private String projectFolderId;
    private String projectFolderName;
    private LocalDateTime completedAt;
    private Boolean reconstructed;
    private String reason;
    private String sourceItemId;
    private String createdById;
    private LocalDateTime createdAt;

    public static PayrollPeriodItemResponse fromEntity(PayrollPeriodItem item) {
        return fromEntity(item, null);
    }

    public static PayrollPeriodItemResponse fromEntity(PayrollPeriodItem item, String periodName) {
        return PayrollPeriodItemResponse.builder()
                .id(item.getId())
                .payrollPeriodId(item.getPayrollPeriodId())
                .periodName(periodName)
                .kind(item.getKind() != null ? item.getKind().name() : null)
                .taskId(item.getTaskId())
                .assigneeId(item.getAssigneeId())
                .valueVnd(clean(item.getValueVnd()))
                .editorCurrency(item.getEditorCurrency())
                .editorAmount(clean(item.getEditorAmount()))
                .title(item.getTitle())
                .clientId(item.getClientId())
                .clientName(item.getClientName())
                .brandName(item.getBrandName())
                .projectName(item.getProjectName())
                .projectFolderId(item.getProjectFolderId())
                .projectFolderName(item.getProjectFolderName())
                .completedAt(item.getCompletedAt())
                .reconstructed(item.getReconstructed())
                .reason(item.getReason())
                .sourceItemId(item.getSourceItemId())
                .createdById(item.getCreatedById())
                .createdAt(item.getCreatedAt())
                .build();
    }
}
