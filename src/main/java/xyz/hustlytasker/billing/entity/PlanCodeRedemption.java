package xyz.hustlytasker.billing.entity;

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
import xyz.hustlytasker.common.entity.ProfileScopedEntity;

import java.time.LocalDateTime;

/**
 * Một lượt nhập {@link PlanRedemptionCode} — sổ như {@link GatewayTransaction}: nhập code LÀ một giao dịch tiền
 * thật (gói X trong Y ngày không thu tiền). UNIQUE {@code (codeId, profileId)}: một profile không nhập lại cùng
 * một code (chặn cộng dồn {@code maxUses} của code chiến dịch).
 */
@Entity
@Table(name = "\"PlanCodeRedemption\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlanCodeRedemption implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"codeId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String codeId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "\"subscriptionId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String subscriptionId;

    @Column(name = "\"redeemedAt\"", nullable = false, updatable = false)
    private LocalDateTime redeemedAt;
}
