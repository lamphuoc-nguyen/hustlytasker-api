package xyz.hustlytasker.finance.invoice;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.entity.InvoiceItem;
import xyz.hustlytasker.finance.repository.InvoiceItemRepository;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * D1 — implementation duy nhất của {@link InvoicePortalQuery}, phía {@code finance} (module sở hữu
 * {@code Invoice}/{@code InvoiceItem} thật). Xem javadoc {@link InvoicePortalQuery} cho lý do pattern này
 * tồn tại — cùng khuôn {@code payroll.rank.MonthlyRankQueryAdapter} (F13 D1).
 *
 * <p>Payroll period round B (V85): each view carries the invoice's {@code payrollPeriodId} and that period's current name.
 * Names are looked up per invoice WORKSPACE through {@link PayrollPeriodQuery} (one list per workspace for a list, one
 * lookup for a single invoice), and a period id resolves only inside the invoice's own workspace — never another
 * workspace's or another agency's period, whatever the column says.
 */
@Component
@RequiredArgsConstructor
public class InvoicePortalQueryAdapter implements InvoicePortalQuery {

    private final InvoiceRepository invoiceRepository;
    private final InvoiceItemRepository invoiceItemRepository;
    private final PayrollPeriodQuery payrollPeriodQuery;

    @Override
    public List<InvoiceView> findPortalInvoicesByWorkspaceIdIn(Collection<String> workspaceIds,
                                                                Collection<Integer> clientIds) {
        List<Invoice> invoices = invoiceRepository.findPortalInvoicesByWorkspaceIdIn(workspaceIds, clientIds);
        // workspaceId -> (periodId -> name), filled only for the workspaces whose invoices name a period.
        Map<String, Map<String, String>> namesByWorkspace = new HashMap<>();
        invoices.stream()
                .filter(i -> i.getPayrollPeriodId() != null && i.getWorkspaceId() != null)
                .map(Invoice::getWorkspaceId)
                .distinct()
                .forEach(ws -> {
                    Map<String, String> names = new HashMap<>();
                    payrollPeriodQuery.listPeriods(ws).forEach(p -> names.put(p.id(), p.name()));
                    namesByWorkspace.put(ws, names);
                });
        return invoices.stream()
                .map(i -> toView(i, i.getPayrollPeriodId() == null || i.getWorkspaceId() == null ? null
                        : namesByWorkspace.getOrDefault(i.getWorkspaceId(), Map.of()).get(i.getPayrollPeriodId())))
                .toList();
    }

    @Override
    public Optional<InvoiceView> findById(String invoiceId) {
        return invoiceRepository.findById(invoiceId).map(i -> toView(i, periodName(i)));
    }

    @Override
    public List<InvoiceItemView> findItemsByInvoiceIdIn(Collection<String> invoiceIds) {
        return invoiceItemRepository.findByInvoiceIdIn(invoiceIds).stream()
                .map(InvoicePortalQueryAdapter::toItemView)
                .toList();
    }

    /** The name of the invoice's period inside its own workspace; null when it has none (or it does not resolve there). */
    private String periodName(Invoice i) {
        if (i.getPayrollPeriodId() == null || i.getWorkspaceId() == null) {
            return null;
        }
        return payrollPeriodQuery.stateOf(i.getPayrollPeriodId(), i.getWorkspaceId())
                .map(PayrollPeriodQuery.PeriodState::name)
                .orElse(null);
    }

    private static InvoiceView toView(Invoice i, String periodName) {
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
                i.getBillingSnapshot(),
                i.getPayrollPeriodId(),
                Objects.isNull(i.getPayrollPeriodId()) ? null : periodName,
                // V99: the edited sheet. clientDepositDeducted is null on rows that never recorded it (pre-VQ-01 app rows) —
                // readers then infer the deposit from the two printed figures, as before.
                new InvoicePortalQuery.Sheet(i.getTitle(), i.getDueDateLabel(), i.getPoReference(), i.getNotes(), i.getTerms(),
                        i.getPaymentLink(), i.getDiscountPercent(), i.getDiscountAmount(), i.getTaxPercent(), i.getTaxAmount(),
                        i.getClientDepositDeducted(), i.getClientSnapshot())
        );
    }

    private static InvoiceItemView toItemView(InvoiceItem it) {
        return new InvoiceItemView(it.getInvoiceId(), it.getDescription(), it.getQuantity(),
                it.getUnitPrice(), it.getAmount(), it.getDiscountPercent(), it.getSortOrder(), it.getGroupLabel());
    }
}
