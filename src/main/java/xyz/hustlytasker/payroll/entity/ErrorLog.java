package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * F13 · Payroll — đọc-ONLY ({@code V1__baseline.sql:722}). msg#18 chỉ cần
 * {@code SUM(calculatedScore) GROUP BY userId} cho một cycle; không entity/repository nào của F13 ghi
 * vào bảng này hay đọc {@code ErrorDictionary} mà {@code errorId} trỏ tới ({@code penalty}/
 * {@code severity} đã được gộp sẵn vào {@code calculatedScore}).
 *
 * <p>KHÔNG extend {@link xyz.hustlytasker.common.entity.BaseEntity} — bảng chỉ có
 * {@code createdAt timestamp DEFAULT CURRENT_TIMESTAMP NOT NULL}, không có {@code updatedAt}.
 *
 * <p><b>{@code calculatedScore} là {@code integer NOT NULL}</b>, không phải {@code Decimal} như class
 * diagram F13 vẽ.
 *
 * <p><b>"Cho một cycle" = lọc theo {@code workspaceId}</b>, không phải khoảng ngày — bảng không có
 * cột {@code month}/{@code year}, và D11 đã xác nhận trong data model này một {@code Workspace} CHÍNH
 * LÀ một cycle (F02 rollover tạo Workspace mới mỗi tháng), nên {@code workspaceId} một mình đã đủ xác
 * định cycle.
 */
@Entity
@Table(name = "\"ErrorLog\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ErrorLog implements WorkspaceScopedEntity {

    @Id
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"taskId\"", nullable = false, columnDefinition = "text")
    private String taskId;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "\"errorId\"", nullable = false, columnDefinition = "text")
    private String errorId;

    @Column(name = "frequency", nullable = false)
    private Integer frequency;

    @Column(name = "\"calculatedScore\"", nullable = false)
    private Integer calculatedScore;

    @Column(name = "\"detectedById\"", nullable = false, columnDefinition = "text")
    private String detectedById;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;
}
