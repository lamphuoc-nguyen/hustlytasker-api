package xyz.hustlytasker.finance;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Payroll period round B — V85 ({@code "Invoice"."payrollPeriodId"}) on the real migration chain (Flyway + JDBC, no Spring
 * context, pattern {@code PayrollPeriodLegacyMigrationIntegrationTest}).
 *
 * <ol>
 *   <li>migrate to V79 and write legacy invoices (before periods existed). Section 10 of
 *       {@code QA-OUTPUT/fix-evidence/ka-preview.sql} is run there (the same text, {@link #PREVIEW_SECTION_10}) and must
 *       predict what V85 will do;</li>
 *   <li>migrate to V83 (V80 puts every task of a workspace into that workspace's own period), then write invoices of tasks
 *       in a period made after V80, and invoices mixing two periods;</li>
 *   <li>migrate to V85 and read back: an invoice is stamped only when ALL its linked tasks (lines + claimed tasks) carry the
 *       same period of the invoice's own workspace; mixed, none, foreign, no workspace → NULL.</li>
 * </ol>
 */
@Testcontainers
class InvoicePayrollPeriodMigrationIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final Timestamp OLD = Timestamp.valueOf("2026-09-01 08:00:00");

    /** Section 10 of ka-preview.sql, verbatim (keep the two in step). */
    static final String PREVIEW_SECTION_10 = """
            WITH linked AS (
                    SELECT it."invoiceId" AS invoice_id, it."taskId" AS task_id
                      FROM "InvoiceItem" it
                     WHERE it."taskId" IS NOT NULL
                    UNION
                    SELECT t."invoiceId", t.id
                      FROM "Task" t
                     WHERE t."invoiceId" IS NOT NULL),
                per_invoice AS (
                    SELECT l.invoice_id,
                           count(*) FILTER (WHERE t."workspaceId" IS NULL) AS tasks_without_workspace,
                           count(DISTINCT t."workspaceId")                 AS task_workspaces,
                           min(t."workspaceId")                            AS task_workspace
                      FROM linked l
                      JOIN "Task" t ON t.id = l.task_id
                     GROUP BY l.invoice_id),
                verdict AS (
                    SELECT i.status::text AS status,
                           CASE WHEN p.invoice_id IS NULL                THEN '2 null: no linked task (free lines only)'
                                WHEN i."workspaceId" IS NULL             THEN '3 null: invoice without workspace'
                                WHEN p.tasks_without_workspace > 0       THEN '4 null: a linked task without workspace (no period)'
                                WHEN p.task_workspaces > 1               THEN '5 null: tasks of several workspaces (several periods)'
                                WHEN p.task_workspace <> i."workspaceId" THEN '6 null: every task in another workspace'
                                ELSE                                          '1 stamped: the workspace''s own legacy period' END AS outcome
                      FROM "Invoice" i
                      LEFT JOIN per_invoice p ON p.invoice_id = i.id)
            SELECT outcome,
                   count(*)                                   AS invoices,
                   count(*) FILTER (WHERE status = 'DRAFT')   AS draft,
                   count(*) FILTER (WHERE status = 'SENT')    AS sent,
                   count(*) FILTER (WHERE status = 'PAID')    AS paid,
                   count(*) FILTER (WHERE status = 'OVERDUE') AS overdue,
                   count(*) FILTER (WHERE status = 'VOID')    AS void
              FROM verdict
             GROUP BY outcome
             ORDER BY outcome
            """;

    /** outcome -> "invoices/draft/sent/paid/overdue/void", read at V79 by the preview. */
    private static final Map<String, String> preview = new LinkedHashMap<>();

    private static Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    @BeforeAll
    static void migrate() throws Exception {
        flyway("79").migrate();
        try (Connection c = connect()) {
            exec(c, "SET session_replication_role = replica");
            exec(c, "INSERT INTO \"Profile\" (id, name, \"updatedAt\") VALUES ('prof_b', 'PB', now())");
            workspace(c, "ws_x", 9, 2026);
            workspace(c, "ws_y", 9, 2026);
            exec(c, "INSERT INTO \"Client\" (id, name, \"updatedAt\", \"profileId\") VALUES (951, 'Ronda', now(), 'prof_b')");
            for (String id : new String[] {"tx1", "tx2", "tx3", "tx4", "tx5", "tx_void1", "tx_void2", "tx_nows"}) {
                task(c, id, "ws_x");
            }
            for (String id : new String[] {"ty1", "ty2", "ty3"}) {
                task(c, id, "ws_y");
            }
            task(c, "t_null", null);

            // 1 stamped — lines + claim, all of ws_x.
            invoice(c, "inv_same", "ws_x", "SENT");
            lines(c, "inv_same", "tx1", "tx2");
            claim(c, "inv_same", "tx1", "tx2");
            // 1 stamped — VOID: its tasks were released (no claim left), its lines still name them.
            invoice(c, "inv_void", "ws_x", "VOID");
            lines(c, "inv_void", "tx_void1", "tx_void2");
            // 1 stamped — claimed tasks only, no task line (a legacy shape).
            invoice(c, "inv_paid", "ws_x", "PAID");
            claim(c, "inv_paid", "tx4");
            // 2 null — free lines only.
            invoice(c, "inv_free", "ws_x", "SENT");
            lines(c, "inv_free", (String) null);
            // 3 null — the invoice has no workspace.
            invoice(c, "inv_nows", null, "SENT");
            lines(c, "inv_nows", "tx_nows");
            // 4 null — a linked task without workspace (V80 gives it no period).
            invoice(c, "inv_nowstask", "ws_x", "SENT");
            lines(c, "inv_nowstask", "t_null");
            claim(c, "inv_nowstask", "t_null");
            // 5 null — tasks of two workspaces = two periods.
            invoice(c, "inv_mixed", "ws_x", "SENT");
            lines(c, "inv_mixed", "tx3", "ty1");
            claim(c, "inv_mixed", "tx3", "ty1");
            // 5 null — the line names a ws_x task, the claim a ws_y task: both count.
            invoice(c, "inv_split", "ws_x", "SENT");
            lines(c, "inv_split", "tx5");
            claim(c, "inv_split", "ty3");
            // 6 null — every task in another workspace than the invoice's.
            invoice(c, "inv_foreign", "ws_x", "SENT");
            lines(c, "inv_foreign", "ty2");
            exec(c, "SET session_replication_role = origin");

            try (PreparedStatement ps = c.prepareStatement(PREVIEW_SECTION_10); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    preview.put(rs.getString("outcome"), rs.getLong("invoices") + "/" + rs.getLong("draft") + "/"
                            + rs.getLong("sent") + "/" + rs.getLong("paid") + "/" + rs.getLong("overdue") + "/"
                            + rs.getLong("void"));
                }
            }
        }

        flyway("83").migrate();
        try (Connection c = connect()) {
            exec(c, "SET session_replication_role = replica");
            // A period made by the app after V80, next to ws_x's own legacy period.
            exec(c, "INSERT INTO \"PayrollPeriod\" (id, \"workspaceId\", \"profileId\", name, status, \"createdAt\", \"updatedAt\") "
                    + "VALUES ('pp_x_oct', 'ws_x', 'prof_b', 'October 2026', 'OPEN', now(), now())");
            periodTask(c, "tp1", "ws_x", "pp_x_oct");
            periodTask(c, "tp2", "ws_x", "pp_x_oct");
            periodTask(c, "tp3", "ws_x", "pp_x_oct");
            // tp4_own sits in ws_x's own legacy period (the one V80 gave tx1).
            periodTask(c, "tp4_own", "ws_x", null);
            exec(c, "UPDATE \"Task\" SET \"payrollPeriodId\" = (SELECT \"payrollPeriodId\" FROM \"Task\" WHERE id = 'tx1') "
                    + "WHERE id = 'tp4_own'");
            invoice(c, "inv_oct", "ws_x", "SENT");
            lines(c, "inv_oct", "tp1", "tp2");
            claim(c, "inv_oct", "tp1", "tp2");
            invoice(c, "inv_two_periods", "ws_x", "SENT");
            lines(c, "inv_two_periods", "tp3", "tp4_own");
            claim(c, "inv_two_periods", "tp3", "tp4_own");
            exec(c, "SET session_replication_role = origin");
        }

        flyway("85").migrate();
    }

    @Test
    void thePreviewPredictsEachLegacyOutcome() {
        Map<String, String> expected = new LinkedHashMap<>();
        // invoices/draft/sent/paid/overdue/void
        expected.put("1 stamped: the workspace's own legacy period", "3/0/1/1/0/1");
        expected.put("2 null: no linked task (free lines only)", "1/0/1/0/0/0");
        expected.put("3 null: invoice without workspace", "1/0/1/0/0/0");
        expected.put("4 null: a linked task without workspace (no period)", "1/0/1/0/0/0");
        expected.put("5 null: tasks of several workspaces (several periods)", "2/0/2/0/0/0");
        expected.put("6 null: every task in another workspace", "1/0/1/0/0/0");
        assertEquals(expected, preview);
    }

    @Test
    void legacyInvoicesWhoseTasksShareTheWorkspacesPeriod_areStamped_andThePreviewCountMatches() throws Exception {
        try (Connection c = connect()) {
            String ownX = (String) one(c, "SELECT \"payrollPeriodId\" FROM \"Task\" WHERE id = 'tx1'");
            assertNotNull(ownX, "V80 gave ws_x's tasks its own period");
            assertEquals(ownX, period(c, "inv_same"), "lines + claimed tasks, all in ws_x's period");
            assertEquals(ownX, period(c, "inv_void"), "a VOID invoice is stamped from its lines");
            assertEquals(ownX, period(c, "inv_paid"), "claimed tasks without lines count");
            long stampedLegacy = ((Number) one(c, "SELECT count(*) FROM \"Invoice\" WHERE \"payrollPeriodId\" IS NOT NULL "
                    + "AND id NOT IN ('inv_oct', 'inv_two_periods')")).longValue();
            assertEquals(3L, stampedLegacy, "exactly what section 10 of the preview predicted");
        }
    }

    @Test
    void mixedNoneForeignOrWorkspacelessInvoices_stayNull() throws Exception {
        try (Connection c = connect()) {
            for (String id : new String[] {"inv_free", "inv_nows", "inv_nowstask", "inv_mixed", "inv_split", "inv_foreign",
                    "inv_two_periods"}) {
                assertNull(period(c, id), id);
            }
        }
    }

    @Test
    void anInvoiceOfAPeriodMadeAfterV80_isStampedWithThatPeriod() throws Exception {
        try (Connection c = connect()) {
            assertEquals("pp_x_oct", period(c, "inv_oct"));
        }
    }

    @Test
    void theBackfillLeavesUpdatedAtAlone_andAddsTheRestrictFkAndTheIndex() throws Exception {
        try (Connection c = connect()) {
            assertEquals(0L, ((Number) one(c, "SELECT count(*) FROM \"Invoice\" WHERE \"updatedAt\" <> '"
                    + OLD + "'")).longValue(), "no invoice row is touched beyond the new column");
            assertEquals("r", one(c, "SELECT confdeltype::text FROM pg_constraint WHERE conname = 'Invoice_payrollPeriodId_fkey'"),
                    "ON DELETE RESTRICT");
            assertEquals(1L, ((Number) one(c, "SELECT count(*) FROM pg_indexes WHERE tablename = 'Invoice' "
                    + "AND indexname = 'Invoice_workspaceId_payrollPeriodId_idx'")).longValue());
            // A period an invoice names cannot be deleted (its tasks moved away first, so only the invoice holds it).
            exec(c, "UPDATE \"Task\" SET \"payrollPeriodId\" = NULL WHERE \"payrollPeriodId\" = 'pp_x_oct'");
            SQLException e = assertThrows(SQLException.class,
                    () -> exec(c, "DELETE FROM \"PayrollPeriod\" WHERE id = 'pp_x_oct'"));
            assertEquals("23503", e.getSQLState(), "foreign key violation");
        }
    }

    // ---- fixture helpers -----------------------------------------------------------------------------------------------

    private static void workspace(Connection c, String id, int month, int year) throws SQLException {
        exec(c, "INSERT INTO \"Workspace\" (id, name, \"updatedAt\", status, \"profileId\", \"cycleMonth\", \"cycleYear\") "
                + "VALUES (?, ?, now(), 'ACTIVE', 'prof_b', ?, ?)", id, "WS " + id, month, year);
    }

    private static void task(Connection c, String id, String workspaceId) throws SQLException {
        exec(c, "INSERT INTO \"Task\" (id, title, status, \"workspaceId\", \"isArchived\", value, \"clientId\", \"jobPriceUSD\", "
                        + "\"createdAt\", \"updatedAt\", \"statusChangedAt\") VALUES (?, ?, 'Hoàn tất', ?, false, ?, 951, ?, ?, ?, ?)",
                id, "Task " + id, workspaceId, new BigDecimal("100"), new BigDecimal("10"), OLD, OLD, OLD);
    }

    private static void periodTask(Connection c, String id, String workspaceId, String periodId) throws SQLException {
        exec(c, "INSERT INTO \"Task\" (id, title, status, \"workspaceId\", \"isArchived\", value, \"clientId\", \"jobPriceUSD\", "
                        + "\"payrollPeriodId\", \"createdAt\", \"updatedAt\", \"statusChangedAt\") "
                        + "VALUES (?, ?, 'Hoàn tất', ?, false, ?, 951, ?, ?, ?, ?, ?)",
                id, "Task " + id, workspaceId, new BigDecimal("100"), new BigDecimal("10"), periodId, OLD, OLD, OLD);
    }

    private static void invoice(Connection c, String id, String workspaceId, String status) throws SQLException {
        exec(c, "INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", \"subtotalAmount\", \"totalDue\", "
                        + "status, \"billingSnapshot\", \"workspaceId\", \"profileId\", \"createdAt\", \"updatedAt\") "
                        + "VALUES (?, ?, 951, 'admin', 20, 20, ?::\"InvoiceStatus\", '{}'::jsonb, ?, 'prof_b', ?, ?)",
                id, "INV-" + id, status, workspaceId, OLD, OLD);
    }

    private static void lines(Connection c, String invoiceId, String... taskIds) throws SQLException {
        int n = 0;
        for (String taskId : taskIds) {
            exec(c, "INSERT INTO \"InvoiceItem\" (id, \"invoiceId\", \"taskId\", description, quantity, \"unitPrice\", amount) "
                    + "VALUES (?, ?, ?, 'line', 1, 10, 10)", invoiceId + "_line" + (n++), invoiceId, taskId);
        }
    }

    private static void claim(Connection c, String invoiceId, String... taskIds) throws SQLException {
        for (String taskId : taskIds) {
            exec(c, "UPDATE \"Task\" SET \"invoiceId\" = ?, \"invoiceStatus\" = 'INVOICED' WHERE id = ?", invoiceId, taskId);
        }
    }

    private static String period(Connection c, String invoiceId) throws SQLException {
        return (String) one(c, "SELECT \"payrollPeriodId\" FROM \"Invoice\" WHERE id = '" + invoiceId + "'");
    }

    private static void exec(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.execute();
        }
    }

    private static Object one(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next(), sql);
            return rs.getObject(1);
        }
    }
}
