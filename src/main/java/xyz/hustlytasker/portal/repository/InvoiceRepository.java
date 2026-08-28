package xyz.hustlytasker.portal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.Invoice;

import java.util.Collection;
import java.util.List;

@Repository
public interface InvoiceRepository extends JpaRepository<Invoice, String> {

    /**
     * F09 B7 (msg#9) — hoá đơn mà một token client portal nhìn thấy. Lọc theo cả {@code workspaceId} lẫn
     * {@code clientId}, đúng phạm vi msg#49 mô tả cho đường tải PDF ("invoice.findFirst ngoài scope
     * (clientIds + workspaceIds)") — hai đường phải dùng CÙNG một định nghĩa phạm vi, nếu không danh sách
     * sẽ bày ra hoá đơn mà endpoint PDF trả 404.
     *
     * <p>⚠️ <b>{@code Invoice.workspaceId} là nullable.</b> Một hoá đơn legacy không gắn workspace sẽ
     * không bao giờ khớp {@code IN} và vì thế vô hình trên portal. Đây là hệ quả trực tiếp của việc theo
     * đúng phạm vi hai chiều mà diagram quy định, không phải sơ suất — nhưng nó là câu hỏi cho DỮ LIỆU
     * thật: §2 recon cần đếm {@code workspaceId IS NULL} trên bảng này trước khi go-live, vì nếu phần lớn
     * hoá đơn cũ không có workspace thì khách sẽ mở portal ra và thấy trống.
     */
    @Query("SELECT i FROM Invoice i "
            + "WHERE i.workspaceId IN :workspaceIds AND i.clientId IN :clientIds "
            + "ORDER BY i.issueDate DESC")
    List<Invoice> findPortalInvoicesByWorkspaceIdIn(@Param("workspaceIds") Collection<String> workspaceIds,
                                                    @Param("clientIds") Collection<Integer> clientIds);
}
