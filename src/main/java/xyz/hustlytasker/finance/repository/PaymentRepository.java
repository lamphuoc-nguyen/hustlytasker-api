package xyz.hustlytasker.finance.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.finance.entity.Payment;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, String> {

    // getClientPayments / getPaymentLedger (D8 — không có sequence coverage, xem checklist §1 D8) — lọc
    // CẢ workspaceId lẫn clientId, đúng khuôn findPortalTasksByWorkspaceIdIn/findPortalInvoicesByWorkspaceIdIn
    // của F09 cho cùng kiểu "danh sách theo workspace + client". WorkspaceScopedRepositoryTest đòi
    // workspaceId trong tên method vì Payment implements WorkspaceScopedEntity.
    List<Payment> findByWorkspaceIdAndClientId(String workspaceId, Integer clientId);

    // deletePayment (D8) — nạp có phạm vi trước khi xoá, không tin thẳng path id.
    Optional<Payment> findByIdAndWorkspaceId(String id, String workspaceId);

    /**
     * QA R3 VQ-03 — the payment a Record payment submission with this {@code Idempotency-Key} already recorded in this
     * workspace (at most one: V79's partial UNIQUE index). A fresh statement each call, so after a lost insert race it sees the
     * committed winner.
     */
    Optional<Payment> findByWorkspaceIdAndIdempotencyKey(String workspaceId, String idempotencyKey);

    /**
     * QA R1 VQ-02 — tổng mọi khoản thu gắn với một hoá đơn; {@code PaymentServiceImpl} suy trạng thái hoá đơn từ số này
     * (PAID khi và chỉ khi tổng ≥ {@code totalDue}). Gọi dưới advisory lock {@code "finance:invoice:" + invoiceId}, SAU
     * {@code flush()} để khoản thu vừa ghi/xoá trong cùng transaction được tính. Không có khoản thu nào ⇒ 0.
     */
    @Query("SELECT COALESCE(SUM(p.amount), 0) FROM Payment p WHERE p.workspaceId = :workspaceId AND p.invoiceId = :invoiceId")
    BigDecimal sumAmountByWorkspaceIdAndInvoiceId(@Param("workspaceId") String workspaceId,
                                                  @Param("invoiceId") String invoiceId);

    // FinanceWorkspaceEventListener (WorkspaceHardDeletedEvent) — Payment không có FK nào tới Workspace,
    // nhưng vẫn implements WorkspaceScopedEntity nên cùng phải dọn, đúng tiền lệ PayrollWorkspaceEventListener.
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByWorkspaceId(String workspaceId);
}
