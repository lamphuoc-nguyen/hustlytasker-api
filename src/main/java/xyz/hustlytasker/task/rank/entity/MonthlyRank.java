package xyz.hustlytasker.task.rank.entity;

import jakarta.persistence.*;
import lombok.*;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

// A7 stopgap: MonthlyRank thật thuộc F13 · Payroll (V1__baseline.sql:907, 13 cột: totalTasks,
// totalPenalty, errorRate, isLocked, payrollLockId...). Chỉ map tối thiểu 5 cột F04 cần đọc để chặn
// giao task cho editor Rank D (message #26-27) — module này KHÔNG BAO GIỜ ghi vào bảng MonthlyRank,
// chỉ đọc. TODO(F13): di dời sang module payroll khi F13 build, cùng công thức stopgap của
// tenant.notification (F03 B0).
@Entity
@Table(name = "\"MonthlyRank\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MonthlyRank implements WorkspaceScopedEntity {

    @Id
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "month", nullable = false)
    private Integer month;

    @Column(name = "year", nullable = false)
    private Integer year;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "rank", nullable = false, columnDefinition = "text")
    private String rank;
}
