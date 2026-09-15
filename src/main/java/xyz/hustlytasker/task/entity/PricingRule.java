package xyz.hustlytasker.task.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

/**
 * AF G2 (OPEN_ITEMS N48 (4), D-AF-28) — bảng giá của màn Quick Create/Velox: độ dài video ⇒ giá USD + lương VND.
 *
 * <p>Map đúng 11 cột {@code V1__baseline.sql:1080-1092} (bảng có sẵn từ Neon, 0 file Java trước G): {@code clientId} nullable =
 * rule chung của workspace (FK {@code Client ON DELETE SET NULL}); {@code workspaceId} FK {@code Workspace ON DELETE CASCADE};
 * {@code profileId} NOT NULL không FK (chép từ {@code Workspace.profileId} lúc tạo, đúng hệ cũ). Module {@code task} sở hữu, không
 * phải {@code finance}: {@code finance -> task} đã có, còn rule là dữ liệu của màn Velox (hoá đơn/import không đọc nó, §2.4).
 *
 * <p>{@code ruleType} giữ là chuỗi như DDL ({@code flat} · {@code per_minute} · {@code tiered_duration} · {@code custom}); enum
 * {@code task.pricing.PricingRuleType} là lớp đọc. {@code config} là {@code jsonb} map {@code String} +
 * {@code @JdbcTypeCode(SqlTypes.JSON)} (tiền lệ {@code Invoice}/{@code Event}); <b>một parser</b> {@code PricingRuleConfig.parse}
 * dùng chung cho validate lúc ghi và tính giá lúc đọc (D-AF-29) — không tồn tại config ghi được mà engine không đọc được. Đo Neon
 * 2026-09-14: 2 hàng thật, cả hai {@code tiered_duration}, không khoá lạ ⇒ parse chặt ở cả hai chiều.
 *
 * <p>{@code updatedAt} NOT NULL không default (khác {@code Task}, AF-20): mọi lượt sửa rule đi qua {@code save} nên
 * {@code AuditingEntityListener} của {@link BaseEntity} điền được. {@code isDefault}: một default mỗi workspace — đường ghi bỏ cờ cũ
 * trong cùng transaction, partial unique index V27 làm backstop cho cuộc đua (D-AF-32).
 */
@Entity
@Table(name = "\"PricingRule\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PricingRule extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Column(name = "\"clientId\"")
    private Integer clientId;

    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "\"ruleType\"", nullable = false, columnDefinition = "text")
    private String ruleType;

    /** JSON chuẩn hoá do {@code PricingRuleConfig#toMap(true)} sinh ra — không ghi thẳng map client gửi. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "config", nullable = false, columnDefinition = "jsonb")
    private String config;

    @Builder.Default
    @Column(name = "\"isDefault\"", nullable = false)
    private Boolean isDefault = false;

    @Builder.Default
    @Column(name = "\"sortOrder\"", nullable = false)
    private Integer sortOrder = 0;
}
