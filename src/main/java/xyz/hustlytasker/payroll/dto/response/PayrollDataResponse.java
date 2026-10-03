package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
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

    // V65 — the rate table every payout figure below was converted with; live is false on the fallback table.
    private Instant ratesAsOf;
    private Boolean ratesLive;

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
        // msg#17 — SUM(value) các task TaskStatusCatalog.PENDING_PAY (spec v2 §4 cột "Lương chờ": Quá hạn KHÔNG tính, Q4).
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

        // V65 — the same figures in this member's payout currency (dong unless they chose another). Tasks agreed in
        // that currency count as agreed; the rest, and the bonus, are converted at payoutRate (VND per unit).
        private String payoutCurrency;
        private BigDecimal payoutRate;
        private BigDecimal completedPayout;
        private BigDecimal pendingPayout;
        // null together with bonus.
        private BigDecimal bonusPayout;

        // What the recorded payment was paid in — null together with paidTotalAmount. May differ from payoutCurrency
        // when the member changed currency after being paid.
        private String paidPayoutCurrency;
        private BigDecimal paidPayoutAmount;
        private BigDecimal paidPayoutRate;
    }
}
