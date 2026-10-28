package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.BaseEntity;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.1, §4.2; V80) — a pay period of a workspace, detached from the folder tree.
 * Every task carries one ({@code Task.payrollPeriodId}); the editor's pay follows it. A client invoice is stamped with the
 * period of its tasks when issued (1608) and keeps it when a task moves later — round E, owner Q1=B of 2026-10-13: pay and
 * invoice are independent.
 *
 * <p>Identified by {@link #id} only: {@link #name} is a label (unique per workspace ignoring case, 1606), renaming never
 * reopens anything. "The newest open period" of a workspace — the default for new tasks — is the OPEN row with the greatest
 * {@code createdAt}, ties by greatest {@code id} ({@code PayrollPeriodRepository.findNewest...}).
 *
 * <p>{@link #version} is a manual CAS counter like {@code Task.version} (no {@code @Version}): status and name changes go
 * through the JPQL {@code cas…} updates of {@code PayrollPeriodRepository}, never a whole-entity save of a loaded row.
 *
 * <p>{@link #legacyMonth}/{@link #legacyYear}: the old workspace cycle a legacy period (made by V80) stands for — never set
 * by the app.
 */
@Entity
@Table(name = "\"PayrollPeriod\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollPeriod extends BaseEntity implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private PayrollPeriodStatus status = PayrollPeriodStatus.OPEN;

    @Column(name = "\"openedAt\"", nullable = false)
    private LocalDateTime openedAt;

    @Column(name = "\"openedById\"", columnDefinition = "text")
    private String openedById;

    @Column(name = "\"lockedAt\"")
    private LocalDateTime lockedAt;

    @Column(name = "\"lockedById\"", columnDefinition = "text")
    private String lockedById;

    @Column(name = "\"closedAt\"")
    private LocalDateTime closedAt;

    @Column(name = "\"closedById\"", columnDefinition = "text")
    private String closedById;

    @Column(name = "\"legacyMonth\"", updatable = false)
    private Integer legacyMonth;

    @Column(name = "\"legacyYear\"", updatable = false)
    private Integer legacyYear;

    @Builder.Default
    @Column(name = "version", nullable = false)
    private Integer version = 0;

    /** A period opens when it is created unless the creator says otherwise (the auditing listener runs first). */
    @PrePersist
    void defaultOpenedAt() {
        if (openedAt == null) {
            openedAt = getCreatedAt() != null ? getCreatedAt() : LocalDateTime.now();
        }
    }
}
