package xyz.hustlytasker.task;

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
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Round E (owner decision 2026-10-13, BAO-CAO-KY-LUONG.md §8 question 4 = B) — every task keeps its "last edited" time
 * ({@code Task.updatedAt}) through the migration chain the production cutover runs (Flyway + JDBC, no Spring context, pattern
 * {@code LegacyDataDropMigrationIntegrationTest}).
 *
 * <p>The V51 touch trigger {@code Task_touch_updated_at} stamps {@code localtimestamp} on every UPDATE that changes a row. V63
 * and V64 backfill every task ({@code clientPrice}, {@code editorAmount}); before round E they ran with the trigger on, so the
 * cutover re-stamped every task with the deploy time (and V72 then copied that time into {@code statusChangedAt}). They now
 * hold the trigger off, as V72 and V80 do. Fixture: a database at V62 (the last version before those backfills) with tasks of
 * distinct, old {@code updatedAt} values — a priced and completed one, one without any price, an archived cancelled one —
 * then the whole rest of the chain. Fails if the DISABLE/ENABLE lines are dropped again or a later migration adds a task
 * backfill with the trigger on.
 */
@Testcontainers
class TaskUpdatedAtMigrationChainIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    /** Task id -> its "updatedAt" as seeded at V62 (millisecond precision: the column is timestamp(3)). */
    private static final Map<String, Timestamp> SEEDED = new LinkedHashMap<>();

    static {
        SEEDED.put("t-priced", Timestamp.valueOf("2025-03-04 05:06:07.891"));
        SEEDED.put("t-unpriced", Timestamp.valueOf("2025-11-30 23:59:58.001"));
        SEEDED.put("t-archived", Timestamp.valueOf("2026-01-15 12:00:00.5"));
    }

    private static final Timestamp CREATED = Timestamp.valueOf("2024-12-01 09:00:00");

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
        flyway("62").migrate();
        try (Connection c = connect()) {
            exec(c, "SET session_replication_role = replica");
            exec(c, "INSERT INTO \"Profile\" (id, name, \"updatedAt\") VALUES ('prof1', 'P1', now())");
            exec(c, "INSERT INTO \"Workspace\" (id, name, \"updatedAt\", \"profileId\", \"cycleMonth\", \"cycleYear\") "
                    + "VALUES ('ws1', 'Tháng 9/2026', now(), 'prof1', 9, 2026)");
            exec(c, "INSERT INTO \"Task\" (id, title, status, \"workspaceId\", \"isArchived\", \"assigneeId\", value, \"wageVND\", "
                            + "\"jobPriceUSD\", \"completedAt\", \"createdAt\", \"updatedAt\") "
                            + "VALUES ('t-priced', 'Priced', 'Hoàn tất', 'ws1', false, 'ed1', 150000, 150000, 12.5, ?, ?, ?)",
                    Timestamp.valueOf("2025-03-01 10:00:00"), CREATED, SEEDED.get("t-priced"));
            exec(c, "INSERT INTO \"Task\" (id, title, status, \"workspaceId\", \"isArchived\", value, \"wageVND\", \"jobPriceUSD\", "
                            + "\"createdAt\", \"updatedAt\") "
                            + "VALUES ('t-unpriced', 'No price', 'Đang thực hiện', 'ws1', false, 0, NULL, NULL, ?, ?)",
                    CREATED, SEEDED.get("t-unpriced"));
            exec(c, "INSERT INTO \"Task\" (id, title, status, \"workspaceId\", \"isArchived\", \"assigneeId\", value, \"wageVND\", "
                            + "\"jobPriceUSD\", \"createdAt\", \"updatedAt\") "
                            + "VALUES ('t-archived', 'Archived', 'Đã huỷ', 'ws1', true, 'ed1', 90000, NULL, 4, ?, ?)",
                    CREATED, SEEDED.get("t-archived"));
            exec(c, "SET session_replication_role = origin");
        }
        flyway("latest").migrate();
    }

    @Test
    void everyTaskKeepsItsUpdatedAt_toTheMillisecond() throws Exception {
        try (Connection c = connect()) {
            for (Map.Entry<String, Timestamp> seeded : SEEDED.entrySet()) {
                assertEquals(seeded.getValue(), timestamp(c, "SELECT \"updatedAt\" FROM \"Task\" WHERE id = ?", seeded.getKey()),
                        seeded.getKey() + ": no migration after V62 may re-stamp updatedAt");
            }
        }
    }

    @Test
    void theBackfillsStillRan_andStatusChangedAtGotTheRealLastEdit() throws Exception {
        try (Connection c = connect()) {
            // V63: the client price quoted in dollars; V64: the editor's pay as agreed (wage, else value).
            assertAmount("12.5", decimal(c, "SELECT \"clientPrice\" FROM \"Task\" WHERE id = ?", "t-priced"));
            assertAmount("150000", decimal(c, "SELECT \"editorAmount\" FROM \"Task\" WHERE id = ?", "t-priced"));
            assertAmount("0", decimal(c, "SELECT \"editorAmount\" FROM \"Task\" WHERE id = ?", "t-unpriced"));
            assertAmount("4", decimal(c, "SELECT \"clientPrice\" FROM \"Task\" WHERE id = ?", "t-archived"));
            assertAmount("90000", decimal(c, "SELECT \"editorAmount\" FROM \"Task\" WHERE id = ?", "t-archived"));
            // V72: no status history row, so "statusChangedAt" falls back to "updatedAt" — the task's own, not the deploy time.
            for (Map.Entry<String, Timestamp> seeded : SEEDED.entrySet()) {
                assertEquals(seeded.getValue(),
                        timestamp(c, "SELECT \"statusChangedAt\" FROM \"Task\" WHERE id = ?", seeded.getKey()),
                        seeded.getKey() + ": V72 fallback");
            }
        }
    }

    @Test
    void theTouchTriggerIsOnAgainAfterTheChain() throws Exception {
        try (Connection c = connect()) {
            assertEquals("O", string(c, "SELECT tgenabled::text FROM pg_trigger WHERE tgname = ? AND NOT tgisinternal",
                    "Task_touch_updated_at"), "every DISABLE TRIGGER has its ENABLE TRIGGER");
        }
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static void exec(Connection c, String sql, Object... params) throws SQLException {
        if (params.length == 0) {
            try (Statement s = c.createStatement()) {
                s.execute(sql);
            }
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }

    private static Timestamp timestamp(Connection c, String sql, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                assertEquals(true, rs.next(), "row " + id);
                return rs.getTimestamp(1);
            }
        }
    }

    private static BigDecimal decimal(Connection c, String sql, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                assertEquals(true, rs.next(), "row " + id);
                return rs.getBigDecimal(1);
            }
        }
    }

    private static String string(Connection c, String sql, String param) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                assertEquals(true, rs.next(), "row " + param);
                return rs.getString(1);
            }
        }
    }

    private static void assertAmount(String expected, BigDecimal actual) {
        assertNotNull(actual);
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }
}
