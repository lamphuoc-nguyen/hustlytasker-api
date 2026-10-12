package xyz.hustlytasker.portal.pdf;

import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.portal.invoice.InvoicePortalQuery;

import java.util.List;

/**
 * QA R3 VQ-07 (2026-10-09) — the ONE mapping from an issued (stored) invoice to what its PDF prints, used by the client
 * portal route ({@code PortalInvoiceServiceImpl.loadForPdf}) and the admin route ({@code finance.InvoicePdfServiceImpl}, when
 * the invoice number it is sent is a stored invoice of that workspace). Everything comes from the stored row:
 * <ul>
 *   <li>issuer and payment information from the snapshot frozen at issue ({@link IssuedInvoiceSnapshot}) — renaming the
 *       agency or editing its bank details later changes nothing on an issued invoice;</li>
 *   <li>{@code voided} from the status — a VOID invoice prints VOID and no amount due ({@code OpenPdfInvoiceRenderer});</li>
 *   <li>figures and lines as saved (subtotal and total due as fixed at issue, never re-added from the lines).</li>
 * </ul>
 */
public final class IssuedInvoicePdf {

    /** {@code finance.entity.InvoiceStatus.VOID} by name — {@code portal} does not depend on {@code finance}. */
    public static final String VOID = "VOID";

    private IssuedInvoicePdf() {
    }

    public static InvoicePdfData of(InvoicePortalQuery.InvoiceView invoice,
                                    List<InvoicePortalQuery.InvoiceItemView> items,
                                    ObjectMapper objectMapper) {
        IssuedInvoiceSnapshot snapshot = IssuedInvoiceSnapshot.read(invoice.billingSnapshot(), objectMapper);
        return InvoicePdfData.builder()
                .issuerName(snapshot.issuerName())
                .invoiceNumber(invoice.invoiceNumber())
                .issueDate(invoice.issueDate())
                .dueDate(invoice.dueDate())
                .subtotal(invoice.subtotalAmount())
                .totalDue(invoice.totalDue())
                .currency(snapshot.billing() == null ? null : snapshot.billing().currency())
                .billing(snapshot.billing())
                .voided(VOID.equals(invoice.status()))
                .items(items == null ? List.of() : items.stream()
                        .map(it -> InvoicePdfItem.builder()
                                .description(it.description())
                                .quantity(it.quantity())
                                .unitPrice(it.unitPrice())
                                .amount(it.amount())
                                .build())
                        .toList())
                .build();
    }
}
