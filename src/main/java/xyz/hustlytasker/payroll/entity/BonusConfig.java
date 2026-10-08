package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;

import java.math.BigDecimal;

/**
 * F13 · Payroll — cấu hình % thưởng top-1/2/3 của một Profile ({@code V1__baseline.sql:502}), unique
 * {@code profileId}.
 *
 * <p><b>D9 — bảng DUY NHẤT của F13 scope theo Profile, không theo Workspace</b> — KHÔNG có cột
 * {@code workspaceId} nên KHÔNG implement {@link xyz.hustlytasker.common.entity.WorkspaceScopedEntity}
 * (bị {@code WorkspaceScopedRepositoryTest} bỏ qua có chủ đích, không phải sót). Đọc qua
 * {@code Workspace.profileId} (nullable) chứ không qua {@code workspaceId} trực tiếp — nhánh
 * {@code profileId == null} phải fail closed (D9 Chốt), không phải coi như "chưa cấu hình, thưởng 0%".
 *
 * <p><b>D9 đo trên Neon 2026-08-30:</b> đúng 1 dòng {@code BonusConfig} tồn tại — nghĩa là MỌI Profile
 * khác {@code findByProfileId} trả về rỗng là ca THƯỜNG, không phải hiếm.
 */
@Entity
@Table(name = "\"BonusConfig\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
// OC D10 (OPEN_ITEMS N16): Profile-scoped (D9) ⇒ khai ProfileScopedEntity cho trục thứ hai của WorkspaceScopedRepositoryTest.
public class BonusConfig extends BaseEntity implements xyz.hustlytasker.common.entity.ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"profileId\"", nullable = false, unique = true, columnDefinition = "text")
    private String profileId;

    @Builder.Default
    @Column(name = "\"top1Enabled\"", nullable = false)
    private Boolean top1Enabled = true;

    @Builder.Default
    @Column(name = "\"top1Percent\"", nullable = false, precision = 65, scale = 30)
    private BigDecimal top1Percent = BigDecimal.ZERO;

    @Builder.Default
    @Column(name = "\"top2Enabled\"", nullable = false)
    private Boolean top2Enabled = false;

    @Builder.Default
    @Column(name = "\"top2Percent\"", nullable = false, precision = 65, scale = 30)
    private BigDecimal top2Percent = BigDecimal.ZERO;

    @Builder.Default
    @Column(name = "\"top3Enabled\"", nullable = false)
    private Boolean top3Enabled = false;

    @Builder.Default
    @Column(name = "\"top3Percent\"", nullable = false, precision = 65, scale = 30)
    private BigDecimal top3Percent = BigDecimal.ZERO;
}
