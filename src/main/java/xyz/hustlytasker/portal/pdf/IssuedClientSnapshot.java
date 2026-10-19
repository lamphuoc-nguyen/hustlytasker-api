package xyz.hustlytasker.portal.pdf;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Invoice editor (2026-10-17, V99) — the BILL TO block of an issued invoice, read from {@code Invoice.clientSnapshot} (a jsonb
 * column F09 mapped; this API never wrote it before the editor). Frozen at issue, like the billing snapshot: a client renamed
 * later keeps the name it was billed under. Read by key (whitelist), never bound as a whole; a missing, non-object or
 * unreadable snapshot is {@code null} — the invoice renders as it did before V99, with no BILL TO details.
 *
 * <p><b>Legacy rows</b> (final review 2026-10-19): invoices issued by the old Next.js app may carry that app's
 * "presentationSnapshot" in this column, under OTHER keys ({@code clientName}, {@code clientAddress}, {@code customTitle},
 * {@code dueDateLabel}, {@code paymentLink}, {@code currency}, {@code agencyName}). They are deliberately NOT read here: such
 * invoices keep rendering exactly as they do today (no BILL TO details), which is what the editor's release promised for
 * existing invoices. Showing that legacy data is a product decision (open question in the release report). Nothing ever
 * rewrites or merges into this column on an existing row — it is written once, by create, on the new row only.
 */
public record IssuedClientSnapshot(String name, String address, String email) {

    public static final String NAME = "name";
    public static final String ADDRESS = "address";
    public static final String EMAIL = "email";

    private static final Logger log = LoggerFactory.getLogger(IssuedClientSnapshot.class);

    /** The block as frozen, or null when there is none (pre-V99 invoices) or it is unreadable. */
    public static IssuedClientSnapshot read(String snapshotJson, ObjectMapper objectMapper) {
        if (snapshotJson == null || snapshotJson.isBlank()) {
            return null;
        }
        try {
            JsonNode n = objectMapper.readTree(snapshotJson);
            if (n == null || !n.isObject()) {
                return null;
            }
            IssuedClientSnapshot s = new IssuedClientSnapshot(
                    IssuedInvoiceSnapshot.blankToNull(IssuedInvoiceSnapshot.text(n, NAME)),
                    IssuedInvoiceSnapshot.blankToNull(IssuedInvoiceSnapshot.text(n, ADDRESS)),
                    IssuedInvoiceSnapshot.blankToNull(IssuedInvoiceSnapshot.text(n, EMAIL)));
            return s.name == null && s.address == null && s.email == null ? null : s;
        } catch (RuntimeException e) {
            log.warn("portal.invoice.client_snapshot_unreadable length={}", snapshotJson.length(), e);
            return null;
        }
    }
}
