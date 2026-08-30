package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Cluster 1 (msg#5/#6) — payload gộp một lần {@code GET} thay vì bốn round-trip riêng của diagram gốc
 * ({@code user.findMany} + tasks + bonuses + payrolls). Hình dạng chốt ở Giai đoạn B theo nội dung
 * §0/§3 của checklist; {@code PayrollQueryService} (Giai đoạn C) là nơi thật sự ghép dữ liệu và có thể
 * chỉnh lại field nếu thực tế build lộ ra thiếu/thừa — ghi lại chỗ đó nếu xảy ra, đừng âm thầm sửa DTO
 * này mà không note.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollDataResponse {

    private Integer month;
    private Integer year;
    private PayrollLockStatusResponse lockStatus;
    private List<EditorRow> editors;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class EditorRow {
        private String userId;
        private String username;
        private String nickname;

        // msg#16 — SUM(value) các task SALARY_COMPLETED của editor này trong cycle.
        private BigDecimal completedRevenue;
        // msg#17 — SUM(value) các task SALARY_PENDING (D2's mười status).
        private BigDecimal pendingRevenue;

        // msg#18 — tổng calculatedScore (ErrorLog) của editor này trong cycle.
        private Integer totalPenalty;

        // D8 shadow mode: rank hiện luôn "UNRANKED" cho tới khi ngưỡng letter được chốt bằng bảng viết
        // ra — KHÔNG đọc field này như một rank thật cho tới khi đó.
        private String rank;

        // null nếu editor này không nằm trong top-N được thưởng của cycle (§0: 24 rank / 8 bonus đo
        // trên Neon — "mọi người đều có rank, top N mới được thưởng").
        private MonthlyBonusResponse bonus;

        // null nếu chưa confirmPayment cho editor này trong cycle — absence-là-UNPAID (state diagram §4).
        private BigDecimal paidBaseSalary;
        private BigDecimal paidBonus;
        private BigDecimal paidTotalAmount;
        private String paymentStatus;
        private LocalDateTime paidAt;
    }
}
