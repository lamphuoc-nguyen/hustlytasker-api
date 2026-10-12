package xyz.hustlytasker.portal.pdf;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * QA R3 VQ-07 (2026-10-09) — what an invoice's {@code billingSnapshot} (jsonb frozen when the invoice was issued) lets anyone
 * print: the issuer's name and the six PAYMENT INFORMATION fields. The ONE reader of that snapshot — the client portal's page
 * and PDF ({@code PortalInvoiceServiceImpl}) and the admin PDF route ({@code finance.InvoicePdfServiceImpl}) all go through
 * {@link #read}, so no route can print the live agency profile, or a field the others hide.
 *
 * <p><b>Read by key, never bound as a whole</b> (whitelist, see {@link PortalBillingInfo} for the four bank-profile fields
 * that must never reach a client). {@link #ISSUER_NAME} is written by {@code InvoiceServiceImpl.createInvoiceRecord} from the
 * agency's name at issue; invoices issued earlier got it from V79. A snapshot that is missing, not an object or unreadable
 * gives an empty snapshot (the invoice still renders, without those blocks) — never an exception.
 */
public record IssuedInvoiceSnapshot(
        /** The agency that issued the invoice, as named at issue; null when the snapshot has none. */
        String issuerName,
        /** The six whitelisted payment fields; null when the snapshot is missing or unreadable. */
        PortalBillingInfo billing
) {

    /** Key of the issuer's name inside {@code billingSnapshot}. */
    public static final String ISSUER_NAME = "issuerName";

    private static final Logger log = LoggerFactory.getLogger(IssuedInvoiceSnapshot.class);

    private static final IssuedInvoiceSnapshot EMPTY = new IssuedInvoiceSnapshot(null, null);

    public static IssuedInvoiceSnapshot read(String snapshotJson, ObjectMapper objectMapper) {
        if (snapshotJson == null || snapshotJson.isBlank()) {
            return EMPTY;
        }
        try {
            JsonNode n = objectMapper.readTree(snapshotJson);
            if (n == null || !n.isObject()) {
                return EMPTY;
            }
            String issuer = text(n, ISSUER_NAME);
            return new IssuedInvoiceSnapshot(issuer == null || issuer.isBlank() ? null : issuer.trim(),
                    PortalBillingInfo.builder()
                            .beneficiaryName(text(n, "beneficiaryName"))
                            .bankName(text(n, "bankName"))
                            .accountNumber(text(n, "accountNumber"))
                            .swiftCode(text(n, "swiftCode"))
                            .address(text(n, "address"))
                            .currency(text(n, "currency"))
                            .build());
        } catch (RuntimeException e) {
            log.warn("portal.invoice.billing_snapshot_unreadable length={}", snapshotJson.length(), e);
            return EMPTY;
        }
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }
}
