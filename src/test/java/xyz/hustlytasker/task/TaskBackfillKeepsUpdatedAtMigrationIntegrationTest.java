package xyz.hustlytasker.task;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Cutover rehearsal 1 (2026-10-12, R1-1): the V63/V64 backfills run on every legacy task and used to fire the V51 touch
 * trigger, so every "updatedAt" became the migration's time — and V72 then copied it into "statusChangedAt". Real data
 * carries its edit times across: migrate to V62, write tasks the way the old system left them, migrate to the end, read
 * them back. Flyway + JDBC, no Spring context (pattern {@code PayrollPeriodLegacyMigrationIntegrationTest}).
 */
@Testcontainers
class TaskBackfillKeepsUpdatedAtMigrationIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final Timestamp EDITED = Timestamp.valueOf("2026-03-14 09:30:00");
    private static final Timestamp CREATED = Timestamp.valueOf("2026-03-01 08:00:00");

    private static FluentConfiguration flyway() {
        return Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration");
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    @BeforeAll
    static void migrateLegacyDatabase() throws Exception {
        flyway().target("62").load().migrate();
        try (Connection c = connect()) {
            // A priced task paid from wageVND, and an older one with only "value" (V64 falls back to it).
            exec(c, "INSERT INTO \"Task\" (id, title, status, \"jobPriceUSD\", \"wageVND\", value, \"createdAt\", \"updatedAt\") "
                    + "VALUES ('t_priced', 'Priced', 'Hoàn tất', 120, 750000, 750000, ?, ?)", CREATED, EDITED);
            exec(c, "INSERT INTO \"Task\" (id, title, status, \"jobPriceUSD\", \"wageVND\", value, \"createdAt\", \"updatedAt\") "
                    + "VALUES ('t_value_only', 'Value only', 'Đang thực hiện', 40, NULL, 300000, ?, ?)", CREATED, EDITED);
        }
        flyway().load().migrate();
    }

    @Test
    void theBackfillsKeepEveryTasksLastEditTime() throws Exception {
        try (Connection c = connect()) {
            assertEquals(EDITED, timestamp(c, "SELECT \"updatedAt\" FROM \"Task\" WHERE id = 't_priced'"));
            assertEquals(EDITED, timestamp(c, "SELECT \"updatedAt\" FROM \"Task\" WHERE id = 't_value_only'"));
        }
    }

    @Test
    void statusChangedAtFallsBackToTheRealEditTime() throws Exception {
        // No TaskStatusHistory row before V67 for these tasks, so V72 takes "updatedAt" — the real one.
        try (Connection c = connect()) {
            assertEquals(EDITED, timestamp(c, "SELECT \"statusChangedAt\" FROM \"Task\" WHERE id = 't_priced'"));
            assertEquals(EDITED, timestamp(c, "SELECT \"statusChangedAt\" FROM \"Task\" WHERE id = 't_value_only'"));
        }
    }

    @Test
    void theBackfillsStillFillThePricingColumns() throws Exception {
        try (Connection c = connect()) {
            assertEquals(0, new BigDecimal("120").compareTo(decimal(c, "SELECT \"clientPrice\" FROM \"Task\" WHERE id = 't_priced'")));
            assertEquals(0, new BigDecimal("750000").compareTo(decimal(c, "SELECT \"editorAmount\" FROM \"Task\" WHERE id = 't_priced'")));
            assertEquals(0, new BigDecimal("300000").compareTo(decimal(c, "SELECT \"editorAmount\" FROM \"Task\" WHERE id = 't_value_only'")));
        }
    }

    @Test
    void theTouchTriggerIsBackOnAfterTheMigrations() throws Exception {
        try (Connection c = connect()) {
            exec(c, "INSERT INTO \"Task\" (id, title, status, \"createdAt\", \"updatedAt\") VALUES ('t_edit', 'Edit', 'Nhận task', ?, ?)",
                    CREATED, EDITED);
            exec(c, "UPDATE \"Task\" SET title = 'Edited' WHERE id = 't_edit'");
            assertNotEquals(EDITED, timestamp(c, "SELECT \"updatedAt\" FROM \"Task\" WHERE id = 't_edit'"));
        }
    }

    private static Timestamp timestamp(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getTimestamp(1);
        }
    }

    private static BigDecimal decimal(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getBigDecimal(1);
        }
    }

    private static void exec(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.execute();
        }
    }
}
