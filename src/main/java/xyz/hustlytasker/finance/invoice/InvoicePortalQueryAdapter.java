package xyz.hustlytasker.finance.invoice;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.entity.InvoiceItem;
import xyz.hustlytasker.finance.repository.InvoiceItemRepository;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * D1 — implementation duy nhất của {@link InvoicePortalQuery}, phía {@code finance} (module sở hữu
 * {@code Invoice}/{@code InvoiceItem} thật). Xem javadoc {@link InvoicePortalQuery} cho lý do pattern này
 * tồn tại — cùng khuôn {@code payroll.rank.MonthlyRankQueryAdapter} (F13 D1).
 */
@Component
@RequiredArgsConstructor
public class InvoicePortalQueryAdapter implements InvoicePortalQuery {

    private final InvoiceRepository invoiceRepository;
    private final InvoiceItemRepository invoiceItemRepository;

    @Override
    public List<InvoiceView> findPortalInvoicesByWorkspaceIdIn(Collection<String> workspaceIds,
                                                                Collection<Integer> clientIds) {
        return invoiceRepository.findPortalInvoicesByWorkspaceIdIn(workspaceIds, clientIds).stream()
                .map(InvoicePortalQueryAdapter::toView)
                .toList();
    }

    @Override
    public Optional<InvoiceView> findById(String invoiceId) {
        return invoiceRepository.findById(invoiceId).map(InvoicePortalQueryAdapter::toView);
    }

    @Override
    public List<InvoiceItemView> findItemsByInvoiceIdIn(Collection<String> invoiceIds) {
        return invoiceItemRepository.findByInvoiceIdIn(invoiceIds).stream()
                .map(InvoicePortalQueryAdapter::toItemView)
                .toList();
    }

    private static InvoiceView toView(Invoice i) {
        return new InvoiceView(
                i.getId(),
                i.getInvoiceNumber(),
                i.getClientId(),
                i.getWorkspaceId(),
                i.getIssueDate(),
                i.getDueDate(),
                i.getSubtotalAmount(),
                i.getTotalDue(),
                i.getStatus() == null ? null : i.getStatus().name(),
                i.getFilePath(),
                i.getBillingSnapshot()
        );
    }

    private static InvoiceItemView toItemView(InvoiceItem it) {
        return new InvoiceItemView(it.getInvoiceId(), it.getDescription(), it.getQuantity(),
                it.getUnitPrice(), it.getAmount());
    }
}
