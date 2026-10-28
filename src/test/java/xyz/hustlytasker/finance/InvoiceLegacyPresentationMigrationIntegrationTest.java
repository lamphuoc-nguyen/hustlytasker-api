package xyz.hustlytasker.finance;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.common.exception.AppException;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Owner decision 2026-10-19 (release report question 3) — V100 ({@code V100__invoice_legacy_presentation_conversion.sql})
 * converts the presentation data the legacy app froze in {@code Invoice.clientSnapshot} (agencyName, clientName,
 * clientAddress, customTitle, dueDateLabel, paymentLink, currency) into the fields the new app reads. Real Postgres 18,
 * Flyway + JDBC (no Spring context), seeded with every shape the legacy app — or a hand edit — can have left:
 * <ol>
 *   <li>the production cutover chain: the legacy Prisma schema without Flyway history, baselined at V1, V2 -> latest
 *       (V79 back-fills the issuer name first, V99 adds the columns);</li>
 *   <li>a database already at V99, where the new app wrote or edited rows: nothing it wrote is overwritten;</li>
 *   <li>a second run writes no row (same xmin, same content);</li>
 *   <li>the restore printed in the migration's header puts every row back exactly as it was before V100.</li>
 * </ol>
 */
@Testcontainers
class InvoiceLegacyPresentationMigrationIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:18-alpine");

    private static final String V100 = "db/migration/V100__invoice_legacy_presentation_conversion.sql";
    private static final String KEYS = "'agencyName','clientName','clientAddress','customTitle','dueDateLabel','paymentLink',"
            + "'currency'";

    /**
     * Invoices of the legacy app, legacy Prisma shape (V1 only). The billing snapshot is the whole BillingProfile row, as the
     * old modal sent it. The backslash escapes (line breaks, a control character, a combining accent) are JSON's, inside
     * plain SQL literals.
     */
    private static final String LEGACY_SEED = """
            SET session_replication_role = replica;
            INSERT INTO "Profile" (id, name, "updatedAt") VALUES ('prof1', 'Lumen Agency', now());
            INSERT INTO "Workspace" (id, name, "updatedAt", status, "profileId") VALUES ('ws1', 'Tháng 9/2026', now(), 'ACTIVE', 'prof1');
            INSERT INTO "Client" (id, name, "parentId", "updatedAt", "profileId") VALUES (901, 'Ronda', NULL, now(), 'prof1');
            CREATE TEMP TABLE inv (id text, cs jsonb, bs jsonb, status text, ws text, prof text);
            INSERT INTO inv VALUES
             ('L01', '{"agencyName":"Ánh Dương Studio","clientName":"Công ty TNHH Bình Minh","clientAddress":"12 Lý Thường Kiệt\\nHoàn Kiếm, Hà Nội","customTitle":"HOÁ ĐƠN DỊCH VỤ","dueDateLabel":"Hạn thanh toán","paymentLink":"https://pay.example.com/inv/1","currency":"₫"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L02', '{"agencyName":"Agency Manager","clientName":"Ronda","clientAddress":"","customTitle":"INVOICE","dueDateLabel":"Due Date","paymentLink":"","currency":"$"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L03', '{"agencyName":"   ","clientName":"","clientAddress":" \\n ","customTitle":"\\t","dueDateLabel":"","paymentLink":"   ","currency":""}', NULL, 'PAID', 'ws1', 'prof1'),
             ('L04', '{"agencyName":null,"clientName":{"x":1},"clientAddress":["a"],"customTitle":123,"dueDateLabel":true,"paymentLink":null,"currency":5}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L05', '{"foo":"bar","nested":{"a":1},"clientName":"  Nguye\\u0302\\u0303n  ","clientAddress":"Số 1\\r\\nPhố Huế \\t\\r\\n\\r\\nHà Nội\\u0007","customTitle":"Tiêu đề rất dài Tiêu đề rất dài Tiêu đề rất dài Tiêu đề rất dài Tiêu đề rất dài Tiêu đề rất dài Tiêu đề rất dài Tiêu đề rất dài Tiêu đề\\u0007","dueDateLabel":"Pay\\u0007 by"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L06', '{"name":"Edited By New App","clientName":"Old Name","clientAddress":"Old address","customTitle":"OLD TITLE","dueDateLabel":"Old label","agencyName":"Old Agency"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L07', '{"clientName":"Euro Client","currency":"€","paymentLink":"paypal.me/lumen"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L08', '{"clientName":"JS","paymentLink":"javascript:alert(1)"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L09', '{"clientName":"Spaces","paymentLink":"Pay by bank transfer"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L10', '{"clientName":"No host","paymentLink":"https://"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L11', '{"agencyName":"Void Studio","clientName":"Void Client","clientAddress":"1 Void St","customTitle":"PRO FORMA","dueDateLabel":"Pay by","paymentLink":"https://pay.example.com/void","currency":"$"}', NULL, 'VOID', 'ws1', 'prof1'),
             ('L12', NULL, NULL, 'SENT', 'ws1', 'prof1'),
             ('L13', '"{\\"customTitle\\":\\"X\\"}"', NULL, 'SENT', 'ws1', 'prof1'),
             ('L13b', '["customTitle","clientName"]', NULL, 'SENT', 'ws1', 'prof1'),
             ('L14', '{"clientName":"Bad billing","customTitle":"Quote","agencyName":"Someone","currency":"£"}', '"not an object"', 'SENT', 'ws1', 'prof1'),
             ('L15', '{"clientName":"Orphan","agencyName":"Orphan Studio"}', NULL, 'SENT', NULL, NULL),
             ('L17', '{}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L18', '{"clientName":"Caps","paymentLink":"HTTPS://Pay.Example.com/A?b=1#c"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L19', '{"clientName":"Bad escape","paymentLink":"https://x.com/%zz"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L20', '{"clientName":"Long currency","currency":"US Dollars"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L21', '{"clientName":"Same agency","agencyName":"Lumen Agency"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L22', '{"clientName":"www","paymentLink":"www.example.com/pay?x=1"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L23', '{"clientName":"Underscore host","paymentLink":"https://pay_me.example.com/x"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L24', '{"clientName":"Mixed case","customTitle":"Invoice","dueDateLabel":"due date"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L25', '{"clientName":"Unicode path","paymentLink":"https://pay.example.com/thanh-toán?đơn=1"}', NULL, 'SENT', 'ws1', 'prof1'),
             ('L26', '{"clientName":"Bad port","paymentLink":"https://pay.example.com:abc/x"}', NULL, 'SENT', 'ws1', 'prof1');
            INSERT INTO "Invoice" (id, "invoiceNumber", "clientId", "createdBy", "issueDate", "subtotalAmount", "totalDue", status,
                                   "billingSnapshot", "clientSnapshot", "workspaceId", "profileId", "createdAt", "updatedAt")
            SELECT id, 'INV-' || id, 901, 'admin1', '2026-08-01', 45, 45, status::"InvoiceStatus",
                   COALESCE(bs, '{"id":"bp1","profileName":"Main","beneficiaryName":"NGUYEN VAN A","bankName":"Vietcombank","accountNumber":"0011223344","swiftCode":"BFTVVNVX","address":"198 Trần Quang Khải","currency":"$","isDefault":true,"notes":"internal","profileId":"prof1"}'::jsonb),
                   cs, ws, prof, '2026-08-01 10:00', '2026-08-01 10:00'
            FROM inv;
            UPDATE "Invoice" SET "billingSnapshot" = "billingSnapshot" || '{"currency":null}' WHERE id = 'L07';
            SET session_replication_role = origin;
            """;

    /** Only on a database at V99: a legacy row the new app edited, and a row the new app issued. */
    private static final String NEW_APP_SEED = """
            SET session_replication_role = replica;
            UPDATE "Invoice" SET title = 'NEW TITLE',
                   "billingSnapshot" = "billingSnapshot" || '{"issuerName":"New Agency","issuerAddress":"","issuerEmail":""}'
             WHERE id = 'L06';
            INSERT INTO "Invoice" (id, "invoiceNumber", "clientId", "createdBy", "issueDate", "subtotalAmount", "totalDue", status,
                                   "billingSnapshot", "clientSnapshot", "workspaceId", "profileId", "createdAt", "updatedAt",
                                   title, "paymentLink")
            VALUES ('N16', 'INV-N16', 901, 'admin1', '2026-10-17', 10, 10, 'SENT',
                    '{"issuerName":"Lumen Agency","issuerAddress":"1 Street","issuerEmail":"a@b.co","beneficiaryName":"X","bankName":"Y","accountNumber":"1","swiftCode":"","address":"","currency":"USD"}',
                    '{"name":"Northwind","address":"1 Harbour St","email":"ap@nw.example"}', 'ws1', 'prof1', now(),
                    '2026-10-17 10:00', 'Tax invoice', 'https://pay.example.com/n16');
            SET session_replication_role = origin;
            """;

    /**
     * Review 2026-10-19 — payment links V100 must judge exactly as the editor does ({@code InvoiceSheet.paymentLink}:
     * http(s), no blank, ≤ 500 UTF-16 chars, {@code java.net.URI} finds a host): converted when the editor accepts them,
     * left out otherwise. Seeded on the V99 database as legacy rows holding only a paymentLink; every one is already clean
     * text (NFC, no control character, trimmed), so V100's cleaning leaves it as is.
     */
    private static final List<String> PARITY_LINKS = List.of(
            "https://pay.example.com/inv/1", "HTTPS://Pay.Example.com/A?b=1#c", "http://pay.example.com",
            // non-ASCII in the path / query / fragment / user info: URI's "other" characters — accepted
            "https://pay.example.com/ü", "https://example.com/thanh-toán?x=đ", "https://pay.example.com/x?é#é",
            "https://üser@pay.example.com/x", "https://pay.example.com/a¡b", "https://pay.example.com/a​b",
            "https://pay.example.com/a﻿b", "https://pay.example.com/😀",
            // ...but not the ISO controls U+0080-U+009F nor a Unicode space (Zs / Zl / Zp), nor a non-ASCII host
            "https://pay.example.com/a\u0080b", "https://pay.example.com/a\u0085b", "https://pay.example.com/a b",
            "https://pay.example.com/a ", "https://pay.example.com/a b", "https://pay.example.com/a b",
            "https://pay.example.com/a　b", "https://pay.exämple.com/x",
            // ports: numeric or empty — accepted; anything else leaves URI without a host
            "https://pay.example.com:8080/x", "https://pay.example.com:/x", "https://example.com.:443/x",
            "https://pay.example.com:abc/x", "https://pay.example.com:8080:9/x", "https://pay.example.com:99999999999/x",
            // hosts: IPv4, one label, a DNS name whose last label starts with a letter
            "https://1.2.3.4/x", "https://001.002.003.004/x", "https://123/x", "https://localhost/x", "https://pay.example.com./x",
            "https://a.b-c.d1/x", "https://pay.example.c0m/x", "https://user:pw@pay.example.com/x",
            "https://pay.123/x", "https://1.2.3/x", "https://999.1.1.1/x", "https://a.1b/x", "https://pay.example.0com/x",
            "https://pay-.example.com/x", "https://-pay.example.com/x", "https://pay_me.example.com/x", "https://a@b@c.com/x",
            "https://",
            // brackets only in the query / fragment; '%' only as %XX; one '#'; the characters URI refuses
            "https://pay.example.com/?a[0]=1", "https://pay.example.com/x#[1]", "https://pay.example.com/a[0]",
            "https://pay.example.com?q", "https://pay.example.com#f", "https://pay.example.com/x?a=1#f?g/h:@",
            "https://pay.example.com/x%20y", "https://pay.example.com/x?y=%zz", "https://pay.example.com/x%2",
            "https://pay.example.com/x#a#b", "https://pay.example.com/a|b", "https://pay.example.com/a{b",
            "https://pay.example.com/a\\b", "https://pay.example.com/a^b", "https://pay.example.com/a`b",
            "https://pay.example.com/a\"b", "https://pay.example.com/a<b",
            // the 500-character limit counts UTF-16 units, as Java does (an emoji is 2)
            "https://pay.example.com/" + "a".repeat(476), "https://pay.example.com/" + "a".repeat(477),
            "https://pay.example.com/" + "😀".repeat(238), "https://pay.example.com/" + "😀".repeat(239));

    private static JdbcTemplate cutover;
    private static Map<String, String> cutoverBefore;
    private static JdbcTemplate atV99;
    private static Map<String, String> atV99Before;

    @BeforeAll
    static void migrate() throws Exception {
        // 1. Production cutover: legacy schema + data, no Flyway history, baseline 1, then the whole chain.
        cutover = legacyDatabase("cutover");
        flyway(url("cutover"), "99", true).migrate();
        cutoverBefore = keepBefore(cutover);
        flyway(url("cutover"), null, true).migrate();

        // 2. A database already at V99, where the new app wrote and edited rows.
        atV99 = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()));
        flyway(postgres.getJdbcUrl(), "99", false).migrate();
        atV99.execute(LEGACY_SEED);
        atV99.execute(NEW_APP_SEED);
        seedParityLinks(atV99);
        atV99Before = keepBefore(atV99);
        flyway(postgres.getJdbcUrl(), null, false).migrate();
    }

    @Test
    void theCutoverChain_convertsEveryLegacyKey_intoTheFieldTheNewAppReads() {
        assertTrue(cutover.queryForObject("SELECT max(version::int) FROM flyway_schema_history WHERE success",
                Integer.class) >= 100);

        // L01 — every key, Vietnamese: each one lands where the PDF / portal / list read it.
        assertEquals("HOÁ ĐƠN DỊCH VỤ", col(cutover, "L01", "title"));
        assertEquals("Hạn thanh toán", col(cutover, "L01", "\"dueDateLabel\""));
        assertEquals("https://pay.example.com/inv/1", col(cutover, "L01", "\"paymentLink\""));
        assertEquals("Công ty TNHH Bình Minh", cs(cutover, "L01", "name"));
        assertEquals("12 Lý Thường Kiệt\nHoàn Kiếm, Hà Nội", cs(cutover, "L01", "address"));
        // The issuer name V79 back-filled (the agency's name, a default) gives way to what the old app printed...
        assertEquals("Ánh Dương Studio", bs(cutover, "L01", "issuerName"));
        // ...but the currency already in the billing snapshot is kept (only an empty field is written).
        assertEquals("$", bs(cutover, "L01", "currency"));
        assertEquals("[\"title\", \"dueDateLabel\", \"paymentLink\", \"billTo.name\", \"billTo.address\", \"issuer.name\"]",
                marker(cutover, "L01", "fields"));
        assertEquals("{\"issuer.name\": \"Lumen Agency\"}", marker(cutover, "L01", "previous"));

        // L02 — the legacy defaults print the same as the new ones: only the BILL TO name is written.
        assertNull(col(cutover, "L02", "title"));
        assertNull(col(cutover, "L02", "\"dueDateLabel\""));
        assertNull(col(cutover, "L02", "\"paymentLink\""));
        assertEquals("Ronda", cs(cutover, "L02", "name"));
        assertNull(cs(cutover, "L02", "address"));
        assertEquals("Lumen Agency", bs(cutover, "L02", "issuerName"), "the 'Agency Manager' placeholder is not copied");
        assertEquals("[\"billTo.name\"]", marker(cutover, "L02", "fields"));

        // L05 — cleaned like the editor cleans text: NFC, CRLF -> LF, control characters gone, trimmed, cut at 120.
        assertEquals("Nguyễn", cs(cutover, "L05", "name"));
        assertEquals("Số 1\nPhố Huế\n\nHà Nội", cs(cutover, "L05", "address"));
        assertEquals("Pay by", col(cutover, "L05", "\"dueDateLabel\""));
        String title = col(cutover, "L05", "title");
        assertTrue(title.length() <= 120 && title.startsWith("Tiêu đề rất dài") && !title.endsWith(" ")
                && title.chars().noneMatch(c -> c < 0x20), title);
        assertEquals("bar", cs(cutover, "L05", "foo"), "unknown keys are kept");

        // L06 — the snapshot already has a V99 BILL TO name: kept; the empty fields are filled; the issuer is not replaced.
        assertEquals("Edited By New App", cs(cutover, "L06", "name"));
        assertEquals("Old address", cs(cutover, "L06", "address"));
        assertEquals("OLD TITLE", col(cutover, "L06", "title"));
        assertEquals("Lumen Agency", bs(cutover, "L06", "issuerName"));

        // L07 / L18 / L22 — links: a bare domain gets https://, a valid one is kept as typed; a currency fills an empty one.
        assertEquals("https://paypal.me/lumen", col(cutover, "L07", "\"paymentLink\""));
        assertEquals("€", bs(cutover, "L07", "currency"));
        assertEquals("{\"currency\": null}", marker(cutover, "L07", "previous"));
        assertEquals("HTTPS://Pay.Example.com/A?b=1#c", col(cutover, "L18", "\"paymentLink\""));
        assertEquals("https://www.example.com/pay?x=1", col(cutover, "L22", "\"paymentLink\""));
        // ...a non-ASCII path / query is a link java.net.URI (so the editor) accepts: kept as typed...
        assertEquals("https://pay.example.com/thanh-toán?đơn=1", col(cutover, "L25", "\"paymentLink\""));
        // ...and nothing the editor would refuse becomes a link (the row still gets its BILL TO name) — L26: a port that is
        // not a number leaves java.net.URI without a host.
        for (String id : List.of("L08", "L09", "L10", "L19", "L23", "L26")) {
            assertNull(col(cutover, id, "\"paymentLink\""), id);
            assertEquals("[\"billTo.name\"]", marker(cutover, id, "fields"), id);
        }
        assertEquals("$", bs(cutover, "L20", "currency"), "a 10-character currency is not copied");

        // L24 — the old sheet printed the title exactly as stored: only "INVOICE" itself is the legacy default, so
        // "Invoice" is kept; the due label prints upper-cased on both sheets, so "due date" is the default "DUE DATE".
        assertEquals("Invoice", col(cutover, "L24", "title"));
        assertNull(col(cutover, "L24", "\"dueDateLabel\""));
        assertEquals("[\"title\", \"billTo.name\"]", marker(cutover, "L24", "fields"));

        // L11 — a VOID invoice is converted too (presentation only; its status and money are untouched).
        assertEquals("PRO FORMA", col(cutover, "L11", "title"));
        assertEquals("Void Studio", bs(cutover, "L11", "issuerName"));
        assertEquals("VOID", col(cutover, "L11", "status::text"));

        // L14 — a billing snapshot that is not an object: the billing fields are skipped, the rest converted.
        assertEquals("Quote", col(cutover, "L14", "title"));
        assertEquals("\"not an object\"", col(cutover, "L14", "\"billingSnapshot\"::text"));
        // L15 — no agency found for V79: the issuer name is simply filled.
        assertEquals("Orphan Studio", bs(cutover, "L15", "issuerName"));
        // L21 — the legacy agency name is the name already there: nothing to write for the issuer.
        assertEquals("[\"billTo.name\"]", marker(cutover, "L21", "fields"));

        // Untouched: blank or non-string values (L03, L04), no / unreadable / empty snapshot (L12, L13, L13b, L17).
        for (String id : List.of("L03", "L04", "L12", "L13", "L13b", "L17")) {
            assertEquals(cutoverBefore.get(id), rows(cutover).get(id), id + " is byte for byte as before");
        }

        // Every converted row keeps every legacy key exactly, its money, status, dates and updatedAt.
        List<String> converted = cutover.queryForList("SELECT id FROM \"Invoice\" WHERE \"clientSnapshot\" ? 'legacyConversion'",
                String.class);
        assertEquals(20, converted.size(), converted.toString());
        for (String id : converted) {
            assertEquals(cutover.queryForObject("SELECT jsonb_object_agg(k, v)::text FROM jsonb_each((SELECT \"clientSnapshot\" "
                            + "FROM snap_before WHERE id = ?)) e(k, v) WHERE k IN (" + KEYS + ")", String.class, id),
                    cutover.queryForObject("SELECT jsonb_object_agg(k, v)::text FROM jsonb_each((SELECT \"clientSnapshot\" "
                            + "FROM \"Invoice\" WHERE id = ?)) e(k, v) WHERE k IN (" + KEYS + ")", String.class, id),
                    id + " keeps its legacy keys");
            assertEquals(cutover.queryForObject("SELECT concat_ws('|', \"subtotalAmount\", \"totalDue\", status, \"issueDate\", "
                            + "\"dueDate\", \"updatedAt\", \"createdAt\") FROM snap_before WHERE id = ?", String.class, id),
                    cutover.queryForObject("SELECT concat_ws('|', \"subtotalAmount\", \"totalDue\", status, \"issueDate\", "
                            + "\"dueDate\", \"updatedAt\", \"createdAt\") FROM \"Invoice\" WHERE id = ?", String.class, id), id);
        }
    }

    @Test
    void aDatabaseAtV99_neverOverwritesWhatTheNewAppWrote() {
        // L06, edited by the new app: its title and its issuer (a V99 billing snapshot) stay; the empty fields are filled.
        assertEquals("NEW TITLE", col(atV99, "L06", "title"));
        assertEquals("New Agency", bs(atV99, "L06", "issuerName"));
        assertEquals("Edited By New App", cs(atV99, "L06", "name"));
        assertEquals("Old label", col(atV99, "L06", "\"dueDateLabel\""));
        assertEquals("Old address", cs(atV99, "L06", "address"));
        assertEquals("[\"dueDateLabel\", \"billTo.address\"]", marker(atV99, "L06", "fields"));
        // N16, issued by the new app: not a legacy row at all — byte for byte as before.
        assertEquals(atV99Before.get("N16"), rows(atV99).get("N16"));
        // And the legacy rows convert as on the cutover chain.
        assertEquals("HOÁ ĐƠN DỊCH VỤ", col(atV99, "L01", "title"));
        assertEquals("Công ty TNHH Bình Minh", cs(atV99, "L01", "name"));
        assertEquals("Ánh Dương Studio", bs(atV99, "L01", "issuerName"));
    }

    @Test
    void aLegacyPaymentLink_isConverted_exactlyWhenTheEditorAcceptsIt() throws Exception {
        int accepted = 0;
        for (int i = 0; i < PARITY_LINKS.size(); i++) {
            String link = PARITY_LINKS.get(i);
            boolean editorAccepts = editorAccepts(link);
            accepted += editorAccepts ? 1 : 0;
            assertEquals(editorAccepts ? link : null, col(atV99, "P" + i, "\"paymentLink\""),
                    "link #" + i + " (editor " + (editorAccepts ? "accepts" : "refuses") + "): " + link);
            // A refused link leaves the row with nothing to convert: untouched, no marker.
            assertEquals(editorAccepts, atV99.queryForObject(
                    "SELECT (\"clientSnapshot\" -> 'legacyConversion') IS NOT NULL FROM \"Invoice\" WHERE id = ?", Boolean.class, "P" + i));
        }
        assertTrue(accepted >= 20 && accepted <= PARITY_LINKS.size() - 20, "both outcomes exercised: " + accepted);
        // The one documented gap: an IPv6 host, which the editor accepts, is left out (rare; the preview lists it).
        String ipv6 = "https://[::1]/x";
        assertTrue(editorAccepts(ipv6));
        assertNull(col(atV99, "P-IPV6", "\"paymentLink\""));
    }

    @Test
    void aSecondRun_writesNoRow() throws Exception {
        String script = new ClassPathResource(V100).getContentAsString(StandardCharsets.UTF_8);
        for (JdbcTemplate db : List.of(cutover, atV99)) {
            Map<String, String> before = rowsWithXmin(db);
            db.execute(script);
            db.execute(script);
            assertEquals(before, rowsWithXmin(db), "no row rewritten (same xmin, same content)");
        }
    }

    @Test
    void theRestoreInTheMigrationHeader_putsEveryRowBackExactly() throws Exception {
        JdbcTemplate db = legacyDatabase("restore_check");
        flyway(url("restore_check"), "99", true).migrate();
        Map<String, String> before = keepBefore(db);
        flyway(url("restore_check"), null, true).migrate();
        assertFalse(before.equals(rows(db)), "V100 changed something to restore");

        db.execute(restoreStatement());
        assertEquals(before, rows(db));
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------------

    /** {@link #PARITY_LINKS} (ids P0, P1, ...) and an IPv6 link (P-IPV6), as legacy rows holding only a paymentLink. */
    private static void seedParityLinks(JdbcTemplate db) {
        db.execute((ConnectionCallback<Void>) con -> {
            try (Statement st = con.createStatement()) {
                st.execute("SET session_replication_role = replica");
            }
            try (PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO "Invoice" (id, "invoiceNumber", "clientId", "createdBy", "issueDate", "subtotalAmount", "totalDue",
                                           status, "billingSnapshot", "clientSnapshot", "workspaceId", "profileId", "createdAt",
                                           "updatedAt")
                    VALUES (?, ?, 901, 'admin1', '2026-08-01', 45, 45, 'SENT', '{}'::jsonb,
                            jsonb_build_object('paymentLink', ?::text), 'ws1', 'prof1', '2026-08-01 10:00', '2026-08-01 10:00')
                    """)) {
                for (int i = 0; i <= PARITY_LINKS.size(); i++) {
                    String id = i < PARITY_LINKS.size() ? "P" + i : "P-IPV6";
                    ps.setString(1, id);
                    ps.setString(2, "INV-" + id);
                    ps.setString(3, i < PARITY_LINKS.size() ? PARITY_LINKS.get(i) : "https://[::1]/x");
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (Statement st = con.createStatement()) {
                st.execute("SET session_replication_role = origin");
            }
            return null;
        });
    }

    /** Does the editor accept {@code link}? {@code InvoiceSheet.paymentLink} (package-private, so called reflectively). */
    private static boolean editorAccepts(String link) throws Exception {
        Method paymentLink = Class.forName("xyz.hustlytasker.finance.service.impl.InvoiceSheet")
                .getDeclaredMethod("paymentLink", String.class);
        paymentLink.setAccessible(true);
        try {
            return paymentLink.invoke(null, link) != null;
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof AppException) {
                return false;
            }
            throw e;
        }
    }

    /** The UPDATE of the "Restore" block in V100's header, uncommented (the flyway_schema_history line left out). */
    private static String restoreStatement() throws Exception {
        String src = new ClassPathResource(V100).getContentAsString(StandardCharsets.UTF_8);
        String block = src.substring(src.indexOf("-- Restore (manual"), src.indexOf("WITH legacy AS ("));
        return block.lines().filter(l -> l.startsWith("--   ")).map(l -> l.substring(5))
                .filter(l -> !l.startsWith("DELETE FROM flyway_schema_history")).collect(Collectors.joining("\n"));
    }

    private static String url(String database) {
        return postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/" + database);
    }

    /** A database with the legacy Prisma schema (V1, no Flyway history) and the legacy invoices. */
    private static JdbcTemplate legacyDatabase(String name) throws Exception {
        new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()))
                .execute("CREATE DATABASE " + name);
        JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(url(name), postgres.getUsername(), postgres.getPassword()));
        db.execute(new ClassPathResource("db/migration/V1__baseline.sql").getContentAsString(StandardCharsets.UTF_8));
        db.execute(LEGACY_SEED);
        return db;
    }

    private static Flyway flyway(String url, String target, boolean baseline) {
        var config = Flyway.configure().dataSource(url, postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").defaultSchema("public");
        if (baseline) {
            config.baselineOnMigrate(true).baselineVersion("1");
        }
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    /** The invoices before V100: copied to table snap_before (for the per-column checks) and returned as {@link #rows}. */
    private static Map<String, String> keepBefore(JdbcTemplate db) {
        db.execute("CREATE TABLE snap_before AS SELECT * FROM \"Invoice\"");
        return rows(db);
    }

    /** Every invoice as one JSON text (all columns), by id. */
    private static Map<String, String> rows(JdbcTemplate db) {
        return db.queryForList("SELECT id, to_jsonb(i)::text AS r FROM \"Invoice\" i").stream()
                .collect(Collectors.toMap(m -> (String) m.get("id"), m -> (String) m.get("r")));
    }

    private static Map<String, String> rowsWithXmin(JdbcTemplate db) {
        return db.queryForList("SELECT id, xmin::text || ' ' || to_jsonb(i)::text AS r FROM \"Invoice\" i").stream()
                .collect(Collectors.toMap(m -> (String) m.get("id"), m -> (String) m.get("r")));
    }

    private static String col(JdbcTemplate db, String id, String column) {
        return db.queryForObject("SELECT " + column + " FROM \"Invoice\" WHERE id = ?", String.class, id);
    }

    private static String cs(JdbcTemplate db, String id, String key) {
        return db.queryForObject("SELECT \"clientSnapshot\" ->> ? FROM \"Invoice\" WHERE id = ?", String.class, key, id);
    }

    private static String bs(JdbcTemplate db, String id, String key) {
        return db.queryForObject("SELECT \"billingSnapshot\" ->> ? FROM \"Invoice\" WHERE id = ?", String.class, key, id);
    }

    private static String marker(JdbcTemplate db, String id, String key) {
        return db.queryForObject("SELECT (\"clientSnapshot\" -> 'legacyConversion' -> ?)::text FROM \"Invoice\" WHERE id = ?",
                String.class, key, id);
    }
}
