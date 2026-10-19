package xyz.hustlytasker.portal.pdf;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * QA R3 VQ-07 (2026-10-09) — what an invoice's {@code billingSnapshot} (jsonb frozen when the invoice was issued) lets anyone
 * print: the issuer's name and the six PAYMENT INFORMATION fields. The ONE reader of that snapshot — the client portal's page
 * and PDF ({@code PortalInvoiceServiceImpl}), the admin PDF route ({@code finance.InvoicePdfServiceImpl}) and the admin's
 * invoice list ({@code finance.InvoiceServiceImpl.toResponse}) all go through {@link #read}, so no route can print the live
 * agency profile, or a field the others hide.
 *
 * <p><b>Read by key, never bound as a whole</b> (whitelist, see {@link PortalBillingInfo} for the four bank-profile fields
 * that must never reach a client). {@link #ISSUER_NAME} is written by {@code InvoiceServiceImpl.createInvoiceRecord} from the
 * agency's name at issue; invoices issued earlier got it from V79. A snapshot that is missing, not an object or unreadable
 * gives an empty snapshot (the invoice still renders, without those blocks) — never an exception.
 *
 * <p>Invoice editor (V99): {@link #ISSUER_ADDRESS} and {@link #ISSUER_EMAIL} — the rest of the issuer block as edited on
 * the sheet; absent on every invoice issued before (null here, nothing printed).
 */
public record IssuedInvoiceSnapshot(
        /** The agency that issued the invoice, as named at issue; null when the snapshot has none. */
        String issuerName,
        /** The issuer's address as edited on the sheet (V99); null = none. */
        String issuerAddress,
        /** The issuer's contact email as edited on the sheet (V99); null = none. */
        String issuerEmail,
        /** The six whitelisted payment fields; null when the snapshot is missing or unreadable. */
        PortalBillingInfo billing
) {

    /** Key of the issuer's name inside {@code billingSnapshot}. */
    public static final String ISSUER_NAME = "issuerName";
    /** Key of the issuer's address inside {@code billingSnapshot} (V99). */
    public static final String ISSUER_ADDRESS = "issuerAddress";
    /** Key of the issuer's email inside {@code billingSnapshot} (V99). */
    public static final String ISSUER_EMAIL = "issuerEmail";

    private static final Logger log = LoggerFactory.getLogger(IssuedInvoiceSnapshot.class);

    private static final IssuedInvoiceSnapshot EMPTY = new IssuedInvoiceSnapshot(null, null, null, null);

    /** The pre-V99 shape, kept for code that builds one by hand. */
    public IssuedInvoiceSnapshot(String issuerName, PortalBillingInfo billing) {
        this(issuerName, null, null, billing);
    }

    public static IssuedInvoiceSnapshot read(String snapshotJson, ObjectMapper objectMapper) {
        if (snapshotJson == null || snapshotJson.isBlank()) {
            return EMPTY;
        }
        try {
            JsonNode n = objectMapper.readTree(snapshotJson);
            if (n == null || !n.isObject()) {
                return EMPTY;
            }
            return new IssuedInvoiceSnapshot(blankToNull(text(n, ISSUER_NAME)), blankToNull(text(n, ISSUER_ADDRESS)),
                    blankToNull(text(n, ISSUER_EMAIL)),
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

    static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
