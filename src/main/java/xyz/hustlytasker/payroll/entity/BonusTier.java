package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import java.math.BigDecimal;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.4, §4.2, §10.4; V83) — one top-bonus tier of an agency profile: the editor
 * ranked {@link #rank} in a period (by completed pay at Lock; ties: more tasks first, then userId) gets {@link #percent}
 * of their base as bonus when {@link #enabled}. Rank 1..10, each rank once per profile, percent 0..100 (1596).
 *
 * <p>Replaces the three fixed cells of the legacy {@code BonusConfig} (V83 copied each config into tiers 1..3; round E's V86
 * dropped that table). Profile-scoped like it was: no {@code workspaceId}.
 */
@Entity
@Table(name = "\"BonusTier\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BonusTier extends BaseEntity implements ProfileScopedEntity {

    public static final int MAX_TIERS = 10;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "rank", nullable = false)
    private Integer rank;

    @Builder.Default
    @Column(name = "enabled", nullable = false)
    private Boolean enabled = true;

    @Builder.Default
    @Column(name = "percent", nullable = false, precision = 65, scale = 30)
    private BigDecimal percent = BigDecimal.ZERO;
}
