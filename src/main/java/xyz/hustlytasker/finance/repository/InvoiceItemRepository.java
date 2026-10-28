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
     * <p>Invoice editor (V99): ordered by {@code sortOrder} — the position on the sheet — then {@code id}. Lines issued
     * before V99 all carry 0, so they keep the id order they always had.
     */
    @Query("SELECT it FROM InvoiceItem it WHERE it.invoiceId IN :invoiceIds ORDER BY it.invoiceId, it.sortOrder, it.id")
    List<InvoiceItem> findByInvoiceIdIn(@Param("invoiceIds") Collection<String> invoiceIds);
}
