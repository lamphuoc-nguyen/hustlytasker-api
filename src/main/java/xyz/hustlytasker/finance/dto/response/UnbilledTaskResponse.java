package xyz.hustlytasker.finance.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * F14 msg#8-10 — một dòng trong danh sách {@code getUnbilledTasks} trả về. {@code jobPriceUSD} có mặt ở
 * ĐÂY (khác {@code PortalSnapshotResponse.PortalTask}, nơi F09 cố ý giấu mọi cột tiền của Task) — người
 * xem là admin tài chính đã qua {@code verifyFinanceAccess}, không phải khách ẩn danh, và đây chính là số
 * sẽ thành RATE/AMOUNT trên hoá đơn.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UnbilledTaskResponse {

    private String id;
    private String title;
    private Integer clientId;
    private BigDecimal jobPriceUSD;
    /** Payroll period round B — the task's period (null = "Tasks without a period") and that period's current name. */
    private String payrollPeriodId;
    private String payrollPeriodName;
}
