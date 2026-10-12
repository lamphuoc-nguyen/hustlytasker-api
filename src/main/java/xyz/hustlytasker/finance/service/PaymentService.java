package xyz.hustlytasker.finance.service;

import xyz.hustlytasker.finance.dto.request.RecordPaymentRequest;
import xyz.hustlytasker.finance.dto.response.PaymentResponse;

import java.util.List;

/** F14 cụm 4 (msg#41-55) + {@code deletePayment}/{@code getPaymentLedger} (D8, không sequence coverage). */
public interface PaymentService {

    /**
     * A submission without an operation key — every call is a new payment (behaviour before QA R3 VQ-03). Not a default
     * method on purpose: the implementation declares it {@code @Transactional} itself (a default method delegating to the
     * keyed one would run outside the transaction proxy).
     */
    PaymentResponse recordPayment(String callerUserId, String workspaceId, RecordPaymentRequest request);

    /**
     * QA R3 VQ-03 — records a payment once per {@code idempotencyKey} (the {@code Idempotency-Key} header; null or blank =
     * no key). The same key in the same workspace with the same payload (client, amount, invoice, method, note) returns the
     * payment recorded the first time — no second row, no second audit line, no status recompute; with another payload it
     * is refused ({@code FINANCE_PAYMENT_KEY_REUSED}, nothing saved). Two submissions with one key racing: the unique index
     * lets one insert win and the other call fails with a {@code DataIntegrityViolationException} on
     * {@link #IDEMPOTENCY_INDEX} — calling again then returns the winner (the controller does).
     */
    PaymentResponse recordPayment(String callerUserId, String workspaceId, RecordPaymentRequest request,
                                  String idempotencyKey);

    /** V79's partial unique index on {@code ("workspaceId", "idempotencyKey")}. */
    String IDEMPOTENCY_INDEX = "Payment_workspaceId_idempotencyKey_key";

    void deletePayment(String callerUserId, String workspaceId, String paymentId);

    /**
     * D8 — {@code getPaymentLedger} và {@code getClientPayments} đều trả về CÙNG method này: không message
     * nào vẽ ra một hình dạng khác biệt cho "ledger" so với "danh sách payment của một client", nên tách
     * hai action ở tầng route (§2 checklist) nhưng dùng chung một truy vấn thay vì bịa ra hai.
     */
    List<PaymentResponse> getClientPayments(String callerUserId, String workspaceId, Integer clientId);
}
