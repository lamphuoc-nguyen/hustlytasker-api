package xyz.hustlytasker.finance.service;

import xyz.hustlytasker.finance.dto.request.RecordPaymentRequest;
import xyz.hustlytasker.finance.dto.response.PaymentResponse;

import java.util.List;

/** F14 cụm 4 (msg#41-55) + {@code deletePayment}/{@code getPaymentLedger} (D8, không sequence coverage). */
public interface PaymentService {

    PaymentResponse recordPayment(String callerUserId, String workspaceId, RecordPaymentRequest request);

    void deletePayment(String callerUserId, String workspaceId, String paymentId);

    /**
     * D8 — {@code getPaymentLedger} và {@code getClientPayments} đều trả về CÙNG method này: không message
     * nào vẽ ra một hình dạng khác biệt cho "ledger" so với "danh sách payment của một client", nên tách
     * hai action ở tầng route (§2 checklist) nhưng dùng chung một truy vấn thay vì bịa ra hai.
     */
    List<PaymentResponse> getClientPayments(String callerUserId, String workspaceId, Integer clientId);
}
