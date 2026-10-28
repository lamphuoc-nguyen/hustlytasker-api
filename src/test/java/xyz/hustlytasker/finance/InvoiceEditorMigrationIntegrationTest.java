package xyz.hustlytasker.finance;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Invoice editor — V99 ({@code V99__invoice_editor_fields.sql}) on the real migration chain (Flyway + JDBC, no Spring context,
 * pattern {@code InvoicePayrollPeriodMigrationIntegrationTest}):
 * <ol>
 *   <li>a database at V98 with invoices and lines already issued migrates to V99 without touching any of them: every new
 *       column reads NULL / 0, {@code updatedAt} unchanged;</li>
 *   <li>the script is re-runnable as it stands (a second run is a no-op — the production cutover may replay it);</li>
 *   <li>its constraints hold: discount ≥ 0, percents within 0-100, one invoice per (workspace, Idempotency-Key) while any
 *       number of invoices carry no key;</li>
 *   <li>a fresh database migrates V1 → latest in one go (the production cutover chain).</li>
 * </ol>
 */
@Testcontainers
class InvoiceEditorMigrationIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final Timestamp OLD = Timestamp.valueOf("2026-09-01 08:00:00");

    private static Flyway flyway(String url, String target) {
        var config = Flyway.configure()
                .dataSource(url, postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration");
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    @BeforeAll
    static void migrate() throws Exception {
        flyway(postgres.getJdbcUrl(), "98").migrate();
        try (Connection c = connect()) {
            exec(c, "SET session_replication_role = replica");
            exec(c, "INSERT INTO \"Profile\" (id, name, \"updatedAt\") VALUES ('prof_e', 'PE', now())");
            exec(c, "INSERT INTO \"Workspace\" (id, name, \"updatedAt\", status, \"profileId\") "
                    + "VALUES ('ws_e', 'WS E', now(), 'ACTIVE', 'prof_e')");
            exec(c, "INSERT INTO \"Client\" (id, name, \"updatedAt\", \"profileId\") VALUES (961, 'Ronda', now(), 'prof_e')");
            invoice(c, "inv_old_sent", "SENT");
            invoice(c, "inv_old_paid", "PAID");
            exec(c, "INSERT INTO \"InvoiceItem\" (id, \"invoiceId\", description, quantity, \"unitPrice\", amount) "
                    + "VALUES ('it_b', 'inv_old_sent', 'B', 1, 10, 10), ('it_a', 'inv_old_sent', 'A', 2, 5, 10)");
            exec(c, "SET session_replication_role = origin");
        }
        flyway(postgres.getJdbcUrl(), "99").migrate();
    }

    @Test
    void anExistingDatabaseAtV98_migratesWithoutTouchingIssuedInvoices() throws Exception {
        try (Connection c = connect()) {
            assertEquals("99", one(c, "SELECT max(version::int)::text FROM flyway_schema_history WHERE success"));
            for (String id : new String[] {"inv_old_sent", "inv_old_paid"}) {
                for (String column : new String[] {"title", "dueDateLabel", "poReference", "notes", "terms", "paymentLink",
                        "discountPercent", "idempotencyKey", "requestHash"}) {
                    assertNull(one(c, "SELECT \"" + column + "\" FROM \"Invoice\" WHERE id = '" + id + "'"), id + "." + column);
                }
                assertEquals(0, ((BigDecimal) one(c, "SELECT \"discountAmount\" FROM \"Invoice\" WHERE id = '" + id + "'"))
                        .signum(), id + ".discountAmount");
                assertEquals(OLD, one(c, "SELECT \"updatedAt\" FROM \"Invoice\" WHERE id = '" + id + "'"), id + " untouched");
            }
            assertEquals(0L, ((Number) one(c, "SELECT count(*) FROM \"InvoiceItem\" WHERE \"sortOrder\" <> 0 "
                    + "OR \"discountPercent\" IS NOT NULL OR \"groupLabel\" IS NOT NULL")).longValue(), "lines keep their defaults");
            assertEquals("A", one(c, "SELECT description FROM \"InvoiceItem\" WHERE \"invoiceId\" = 'inv_old_sent' "
                    + "ORDER BY \"sortOrder\", id LIMIT 1"), "existing lines keep their id order");
        }
    }

    @Test
    void theScriptIsRerunnable_asItStands() throws Exception {
        String script = new String(InvoiceEditorMigrationIntegrationTest.class
                .getResourceAsStream("/db/migration/V99__invoice_editor_fields.sql").readAllBytes(), StandardCharsets.UTF_8);
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute(script);
            s.execute(script);
            assertEquals(3L, ((Number) one(c, "SELECT count(*) FROM pg_constraint WHERE conname IN ("
                    + "'Invoice_discountAmount_check', 'Invoice_discountPercent_check', 'InvoiceItem_discountPercent_check')"))
                    .longValue());
            assertEquals(1L, ((Number) one(c, "SELECT count(*) FROM pg_indexes WHERE tablename = 'Invoice' "
                    + "AND indexname = 'Invoice_workspaceId_idempotencyKey_key'")).longValue());
        }
    }

    @Test
    void theConstraintsHold() throws Exception {
        try (Connection c = connect()) {
            assertEquals("23514", assertThrows(SQLException.class, () -> exec(c,
                    "UPDATE \"Invoice\" SET \"discountAmount\" = -1 WHERE id = 'inv_old_sent'")).getSQLState());
            assertEquals("23514", assertThrows(SQLException.class, () -> exec(c,
                    "UPDATE \"Invoice\" SET \"discountPercent\" = 100.5 WHERE id = 'inv_old_sent'")).getSQLState());
            assertEquals("23514", assertThrows(SQLException.class, () -> exec(c,
                    "UPDATE \"InvoiceItem\" SET \"discountPercent\" = -0.1 WHERE id = 'it_a'")).getSQLState());

            exec(c, "SET session_replication_role = replica");
            invoice(c, "inv_key_1", "SENT");
            invoice(c, "inv_key_2", "SENT");
            invoice(c, "inv_nokey", "SENT");
            exec(c, "SET session_replication_role = origin");
            exec(c, "UPDATE \"Invoice\" SET \"idempotencyKey\" = 'k-1' WHERE id = 'inv_key_1'");
            SQLException twin = assertThrows(SQLException.class,
                    () -> exec(c, "UPDATE \"Invoice\" SET \"idempotencyKey\" = 'k-1' WHERE id = 'inv_key_2'"));
            assertEquals("23505", twin.getSQLState());
            assertTrue(twin.getMessage().contains("Invoice_workspaceId_idempotencyKey_key"), twin.getMessage());
            assertEquals(4L, ((Number) one(c, "SELECT count(*) FROM \"Invoice\" WHERE \"idempotencyKey\" IS NULL"))
                    .longValue(), "any number of invoices without a key");
        }
    }

    @Test
    void aFreshDatabase_migratesTheWholeChainInOneGo() throws Exception {
        try (Connection c = connect()) {
            exec(c, "CREATE DATABASE fresh_chain");
        }
        String freshUrl = postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/fresh_chain$1");
        flyway(freshUrl, null).migrate();
        try (Connection c = DriverManager.getConnection(freshUrl, postgres.getUsername(), postgres.getPassword())) {
            assertTrue(((Number) one(c, "SELECT max(version::int) FROM flyway_schema_history WHERE success")).intValue() >= 99);
            assertEquals(13L, ((Number) one(c, "SELECT count(*) FROM information_schema.columns WHERE "
                    + "(table_name = 'Invoice' AND column_name IN ('title', 'dueDateLabel', 'poReference', 'notes', 'terms', "
                    + "'paymentLink', 'discountPercent', 'discountAmount', 'idempotencyKey', 'requestHash')) OR "
                    + "(table_name = 'InvoiceItem' AND column_name IN ('sortOrder', 'discountPercent', 'groupLabel'))"))
                    .longValue());
        }
    }

    // ---- fixture helpers -----------------------------------------------------------------------------------------------

    private static void invoice(Connection c, String id, String status) throws SQLException {
        exec(c, "INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", \"subtotalAmount\", \"totalDue\", "
                        + "status, \"billingSnapshot\", \"workspaceId\", \"profileId\", \"createdAt\", \"updatedAt\") "
                        + "VALUES (?, ?, 961, 'admin', 20, 20, ?::\"InvoiceStatus\", '{}'::jsonb, 'ws_e', 'prof_e', ?, ?)",
                id, "INV-" + id, status, OLD, OLD);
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
