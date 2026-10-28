package xyz.hustlytasker.finance.invoice;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.entity.InvoiceStatus;
import xyz.hustlytasker.finance.repository.InvoiceItemRepository;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;
import xyz.hustlytasker.task.rank.PayrollPeriodQuery;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Payroll period round B — the portal's invoice views carry the invoice's period and its name, resolved inside the
 * invoice's OWN workspace only (one period list per workspace for a list): a period id of another workspace never gets a
 * name, whatever the column says.
 */
class InvoicePortalQueryAdapterTest {

    private final InvoiceRepository invoiceRepository = mock(InvoiceRepository.class);
    private final PayrollPeriodQuery periods = mock(PayrollPeriodQuery.class);
    private final InvoicePortalQueryAdapter adapter =
            new InvoicePortalQueryAdapter(invoiceRepository, mock(InvoiceItemRepository.class), periods);

    private static Invoice invoice(String id, String workspaceId, String periodId) {
        return Invoice.builder().id(id).workspaceId(workspaceId).clientId(1).status(InvoiceStatus.SENT)
                .payrollPeriodId(periodId).build();
    }

    @Test
    void aListNamesEachPeriodInsideItsInvoicesWorkspace_onceperWorkspace() {
        when(invoiceRepository.findPortalInvoicesByWorkspaceIdIn(Set.of("ws-a", "ws-b"), Set.of(1))).thenReturn(List.of(
                invoice("i1", "ws-a", "p-a"), invoice("i2", "ws-a", "p-a"), invoice("i3", "ws-b", "p-a"),
                invoice("i4", "ws-b", null)));
        when(periods.listPeriods("ws-a")).thenReturn(List.of(
                new PayrollPeriodQuery.PeriodRef("p-a", "October 2026", PayrollPeriodQuery.PeriodStatus.OPEN)));
        when(periods.listPeriods("ws-b")).thenReturn(List.of());

        List<InvoicePortalQuery.InvoiceView> views =
                adapter.findPortalInvoicesByWorkspaceIdIn(Set.of("ws-a", "ws-b"), Set.of(1));

        assertEquals("October 2026", views.get(0).payrollPeriodName());
        assertEquals("p-a", views.get(1).payrollPeriodId());
        assertEquals("p-a", views.get(2).payrollPeriodId());
        assertNull(views.get(2).payrollPeriodName(), "ws-a's period named on a ws-b invoice: no name leaks across");
        assertNull(views.get(3).payrollPeriodId());
        verify(periods, times(1)).listPeriods("ws-a");
    }

    @Test
    void oneInvoiceNamesItsPeriodThroughItsOwnWorkspace() {
        when(invoiceRepository.findById("i1")).thenReturn(Optional.of(invoice("i1", "ws-a", "p-a")));
        when(invoiceRepository.findById("i2")).thenReturn(Optional.of(invoice("i2", "ws-a", null)));
        when(periods.stateOf("p-a", "ws-a")).thenReturn(Optional.of(
                new PayrollPeriodQuery.PeriodState("p-a", "October 2026", PayrollPeriodQuery.PeriodStatus.CLOSED)));

        assertEquals("October 2026", adapter.findById("i1").orElseThrow().payrollPeriodName());
        assertNull(adapter.findById("i2").orElseThrow().payrollPeriodName());
        verify(periods, never()).stateOf(null, "ws-a");
    }
}
