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
 * Q-A2-3 (2026-09-09) — thành viên POOL của một {@link PlanSubscription}: profile này dùng gói của profile sở
 * hữu, chung trần ghế + dung lượng. {@code profileId} UNIQUE toàn bảng: một profile chỉ ở trong đúng một pool.
 * Profile sở hữu CŨNG có một dòng ở đây (thành viên đầu tiên, tạo cùng lúc với thuê bao) — nhờ vậy mọi query
 * "profile X thuộc gói nào" đi qua đúng MỘT bảng, không phải UNION owner với member.
 *
 * <p>Trần 1/3/5 ({@code Plan.profilesIncluded}) kiểm lúc GẮN, không phải lúc tạo workspace; đường vòng phải
 * chặn là khôi phục {@code Profile} từ thùng rác (P6) khi pool đã đủ — hàng riêng trong rule × path (Giai đoạn E).
 */
@Entity
@Table(name = "\"PlanSubscriptionMember\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlanSubscriptionMember implements ProfileScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"subscriptionId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String subscriptionId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "\"addedAt\"", nullable = false, updatable = false)
    private LocalDateTime addedAt;
}
