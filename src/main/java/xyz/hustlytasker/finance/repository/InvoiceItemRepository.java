package xyz.hustlytasker.finance.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.finance.entity.InvoiceItem;

import java.util.Collection;
import java.util.List;

@Repository
public interface InvoiceItemRepository extends JpaRepository<InvoiceItem, String> {

    /**
     * F09 B7, dời từ {@code portal.repository.InvoiceItemRepository} cùng lượt {@code InvoiceItem}
     * (F14 D1) — các dòng của một TẬP hoá đơn, nạp một lần rồi gom theo {@code invoiceId} ở tầng gọi
     * (đọc qua {@code finance.invoice.InvoicePortalQueryAdapter}, hoặc trực tiếp bởi service của chính
     * {@code finance} khi tạo/void hoá đơn).
     *
     * <p><b>Không có cột thứ tự trong schema.</b> Sắp theo {@code id} để kết quả ổn định giữa hai lần gọi,
     * không phải thứ tự gốc — xem javadoc gốc ở lịch sử F09.
     */
    @Query("SELECT it FROM InvoiceItem it WHERE it.invoiceId IN :invoiceIds ORDER BY it.invoiceId, it.id")
    List<InvoiceItem> findByInvoiceIdIn(@Param("invoiceIds") Collection<String> invoiceIds);
}
