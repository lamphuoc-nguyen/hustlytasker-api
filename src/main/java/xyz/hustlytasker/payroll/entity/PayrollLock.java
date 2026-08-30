package xyz.hustlytasker.payroll.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * F13 · Payroll — khoá một cycle sau khi {@code calculateMonthlyBonus} chạy xong
 * ({@code V1__baseline.sql:1027}), unique {@code (month, year, workspaceId)}.
 *
 * <p>KHÔNG extend {@link xyz.hustlytasker.common.entity.BaseEntity} — bảng không có
 * {@code createdAt}/{@code updatedAt}, chỉ có {@code lockedAt timestamp DEFAULT CURRENT_TIMESTAMP
 * NOT NULL}.
 *
 * <p><b>D10 — thứ tự tạo trong transaction (msg#21-26):</b> dòng này phải là dòng CUỐI CÙNG được tạo
 * trong {@code calculateMonthlyBonus}, SAU {@code MonthlyRank}/{@code MonthlyBonus} — msg#22's
 * re-check bên trong advisory-locked transaction đọc chính dòng này, nên viết nó sớm hơn để lộ một
 * cycle "đã khoá" trong khi bonus rows của nó chưa tồn tại nếu transaction sau đó rollback.
 * {@code MonthlyRank.payrollLockId} trỏ ngược lại {@code id} của dòng này qua một {@code UPDATE}
 * backfill riêng, chạy SAU bước upsert này.
 */
@Entity
@Table(name = "\"PayrollLock\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollLock implements WorkspaceScopedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "month", nullable = false)
    private Integer month;

    @Column(name = "year", nullable = false)
    private Integer year;

    @Builder.Default
    @Column(name = "\"isLocked\"", nullable = false)
    private Boolean isLocked = false;

    @Column(name = "\"lockedAt\"", nullable = false)
    private LocalDateTime lockedAt;

    @Column(name = "\"lockedBy\"", nullable = false, columnDefinition = "text")
    private String lockedBy;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"profileId\"", columnDefinition = "text")
    private String profileId;
}
