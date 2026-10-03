package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

/**
 * The currency one member of a workspace (a payroll period) is paid in — V65, unique {@code (workspaceId, userId)}.
 * <b>No row means dong</b>, as every member was paid before payout currencies existed; don't read a missing row as an
 * error. The Salary page shows this member's figures in it and a payment records the amount in it.
 */
@Entity
@Table(name = "\"PayoutCurrency\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayoutCurrency extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    /** A {@code common.fx.BillingCurrency} code. */
    @Column(name = "currency", nullable = false, columnDefinition = "text")
    private String currency;
}
