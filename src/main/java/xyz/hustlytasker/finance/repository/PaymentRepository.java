package xyz.hustlytasker.finance.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.finance.entity.Payment;

import java.util.List;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, String> {

    // getClientPayments / getPaymentLedger (D8 — không có sequence coverage, xem checklist §1 D8) — lọc
    // CẢ workspaceId lẫn clientId, đúng khuôn findPortalTasksByWorkspaceIdIn/findPortalInvoicesByWorkspaceIdIn
    // của F09 cho cùng kiểu "danh sách theo workspace + client". WorkspaceScopedRepositoryTest đòi
    // workspaceId trong tên method vì Payment implements WorkspaceScopedEntity.
    List<Payment> findByWorkspaceIdAndClientId(String workspaceId, Integer clientId);
}
