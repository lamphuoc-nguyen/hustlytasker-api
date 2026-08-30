package xyz.hustlytasker.finance.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.finance.entity.Invoice;

import java.util.Collection;
import java.util.List;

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
}
