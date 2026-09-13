package xyz.hustlytasker.billing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
 * AF A1.7 (V24) — "user này đã dùng thử rồi". Khoá chính là {@code userId}: mỗi người một lần trên mọi profile họ sở hữu
 * (Q-AF-5 = (a)). {@code profileId} chỉ để tra cứu và để lá chắn {@link ProfileScopedEntity} che query nhiều dòng — cố ý không
 * có khoá ngoại sang Profile (xem V24).
 */
@Entity
@Table(name = "\"PlanTrialGrant\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlanTrialGrant implements ProfileScopedEntity {

    @Id
    @Column(name = "\"userId\"", updatable = false, nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "\"subscriptionId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String subscriptionId;

    @Column(name = "\"grantedAt\"", nullable = false, updatable = false)
    private LocalDateTime grantedAt;
}
