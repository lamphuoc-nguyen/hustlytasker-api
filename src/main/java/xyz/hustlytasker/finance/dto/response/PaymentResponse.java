package xyz.hustlytasker.finance.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** F14 msg#54 — hình dạng trả về của {@code recordPayment}, dùng lại cho {@code getClientPayments}/
 * {@code getPaymentLedger} (D8, không có sequence coverage riêng). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PaymentResponse {

    private String id;
    private Integer clientId;
    private String workspaceId;
    private String invoiceId;
    private BigDecimal amount;
    private LocalDateTime paidAt;
    private String method;
    private String note;
    private String recordedById;
}
