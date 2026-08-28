package xyz.hustlytasker.portal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.portal.entity.InvoiceItem;

import java.util.Collection;
import java.util.List;

@Repository
public interface InvoiceItemRepository extends JpaRepository<InvoiceItem, String> {

    /**
     * F09 B7 — các dòng của một TẬP hoá đơn, nạp một lần rồi gom theo {@code invoiceId} ở tầng service.
     *
     * <p><b>Nhận cả tập chứ không nhận một id</b> là cố ý: gọi từng hoá đơn một sẽ là N+1 trên đúng
     * endpoint mà khách mở đầu tiên và mở thường xuyên nhất.
     *
     * <p><b>Không có cột thứ tự trong schema.</b> {@code InvoiceItem} chỉ có
     * {@code id, invoiceId, taskId, description, quantity, unitPrice, amount} — không {@code sortOrder},
     * không {@code createdAt}. Thứ tự dòng mà hoá đơn legacy in ra <b>không khôi phục được</b> từ dữ liệu.
     * Sắp theo {@code id} để kết quả ổn định giữa hai lần gọi (một danh sách nhảy thứ tự mỗi lần tải là
     * lỗi nhìn thấy được), nhưng đừng nhầm đó là thứ tự gốc — khi dựng lại PDF ở Giai đoạn E, đây là một
     * điểm phải hỏi lại, không phải một thứ đã giải quyết.
     *
     * <p>Không lọc phạm vi ở đây: người gọi chỉ truyền vào {@code invoiceId} đã lấy từ truy vấn ĐÃ scope
     * ({@code findPortalInvoicesByWorkspaceIdIn}). Ràng buộc phạm vi thuộc về hoá đơn cha, không thuộc về
     * dòng con — và {@code InvoiceItem} cũng không mang {@code workspaceId} để mà lọc.
     */
    @Query("SELECT it FROM InvoiceItem it WHERE it.invoiceId IN :invoiceIds ORDER BY it.invoiceId, it.id")
    List<InvoiceItem> findByInvoiceIdIn(@Param("invoiceIds") Collection<String> invoiceIds);
}
