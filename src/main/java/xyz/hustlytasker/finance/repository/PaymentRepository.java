package xyz.hustlytasker.finance.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.finance.entity.Payment;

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

    // FinanceWorkspaceEventListener (WorkspaceHardDeletedEvent) — Payment không có FK nào tới Workspace,
    // nhưng vẫn implements WorkspaceScopedEntity nên cùng phải dọn, đúng tiền lệ PayrollWorkspaceEventListener.
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByWorkspaceId(String workspaceId);
}
