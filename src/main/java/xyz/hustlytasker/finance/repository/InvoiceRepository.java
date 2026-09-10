package xyz.hustlytasker.finance.repository;

import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.finance.entity.Invoice;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface InvoiceRepository extends JpaRepository<Invoice, String> {

    /**
     * F09 B7 (msg#9), dời từ {@code portal.repository.InvoiceRepository} cùng lượt {@code Invoice} (F14 D1)
     * — hoá đơn mà một token client portal nhìn thấy, đọc qua {@code finance.invoice.InvoicePortalQueryAdapter}.
     * Lọc theo cả {@code workspaceId} lẫn {@code clientId}, đúng phạm vi msg#49 mô tả cho đường tải PDF
     * ("invoice.findFirst ngoài scope (clientIds + workspaceIds)") — hai đường phải dùng CÙNG một định
     * nghĩa phạm vi, nếu không danh sách sẽ bày ra hoá đơn mà endpoint PDF trả 404.
     *
     * <p>⚠️ <b>{@code Invoice.workspaceId} là nullable.</b> Một hoá đơn legacy không gắn workspace sẽ
     * không bao giờ khớp {@code IN} và vì thế vô hình trên portal — hệ quả trực tiếp của việc theo đúng
     * phạm vi hai chiều mà diagram F09 quy định, không phải sơ suất.
     */
    @Query("SELECT i FROM Invoice i "
            + "WHERE i.workspaceId IN :workspaceIds AND i.clientId IN :clientIds "
            + "ORDER BY i.issueDate DESC")
    List<Invoice> findPortalInvoicesByWorkspaceIdIn(@Param("workspaceIds") Collection<String> workspaceIds,
                                                    @Param("clientIds") Collection<Integer> clientIds);

    // Giai đoạn C, msg#50 recordPayment's link check — cùng phạm vi ba lớp (id + workspaceId + clientId)
    // diagram tả nguyên văn ("invoice.findFirst(id, workspaceId, clientId)").
    Optional<Invoice> findByIdAndWorkspaceIdAndClientId(String id, String workspaceId, Integer clientId);

    // voidInvoice — probe pattern IDOR y hệt TaskRepository.findByIdAndWorkspaceId: cùng 404 cho "không
    // tồn tại" và "tồn tại nhưng khác workspace". Dùng ở CẢ fast pre-check lẫn re-read trong lock (§4).
    Optional<Invoice> findByIdAndWorkspaceId(String id, String workspaceId);

    // getClientInvoices (D8, không sequence coverage) — cùng khuôn findPortalInvoicesByWorkspaceIdIn nhưng
    // cho một client/workspace cụ thể thay vì tập hợp nhiều.
    List<Invoice> findByWorkspaceIdAndClientIdOrderByIssueDateDesc(String workspaceId, Integer clientId);

    /**
     * voidInvoice (§4 state diagram) — {@code pg_advisory_xact_lock}: tự giải phóng khi transaction hiện
     * tại commit/rollback. Tiền tố key {@code "finance:invoice:"} riêng của module này, theo đúng cảnh báo
     * của {@code PayrollLockRepository} (F13): {@code hashtext} là MỘT namespace 32-bit dùng chung cho MỌI
     * advisory lock của cả dự án — thiếu tiền tố là một collision âm thầm với khoá không liên quan. Key
     * thật: {@code "finance:invoice:" + invoiceId} (service ghép).
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void acquireAdvisoryLock(@Param("key") String key);

    // FinanceWorkspaceEventListener (WorkspaceHardDeletedEvent) — Invoice_workspaceId_fkey là SET NULL,
    // không RESTRICT, nên không dọn thì hàng mồ côi sống mãi, không workspaceId-finder nào với tới (§5).
    @Modifying(clearAutomatically = true)
    @Transactional
    void deleteByWorkspaceId(String workspaceId);

    /**
     * F17 E (InvoiceUsagePort): hoá đơn ĐÃ PHÁT HÀNH (không DRAFT) trong [from, to) — bộ đếm theo tháng dương lịch (D4a).
     *
     * <p>F17 F: trạng thái loại trừ đi qua THAM SỐ, không phải literal JPQL. Literal
     * {@code InvoiceStatus.DRAFT} bị Hibernate render thành cast {@code 'DRAFT'::invoicestatus} (không ngoặc kép, chữ
     * thường) trong khi type Postgres là {@code "InvoiceStatus"} ⇒ {@code type "invoicestatus" does not exist} ngay
     * lần đầu Studio tạo hoá đơn sau enforcement-start. Test ghim: BillingGateRuleByPathIntegrationTest
     * .monthlyInvoiceCapOnStudioIsFive — đỏ trước bản vá này.
     */
    @Query("SELECT COUNT(i) FROM Invoice i WHERE i.workspaceId IN :workspaceIds AND i.issueDate >= :from AND i.issueDate < :to "
            + "AND i.status <> :excluded")
    long countIssuedBetween(@Param("workspaceIds") Collection<String> workspaceIds,
                            @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                            @Param("excluded") xyz.hustlytasker.finance.entity.InvoiceStatus excluded);
}
