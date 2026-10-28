package xyz.hustlytasker.payroll;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer;
import org.flywaydb.core.api.FlywayException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Round E (owner decision 2026-10-13, BAO-CAO-KY-LUONG.md §8 question 2 = B) — V86 on the real migration chain (Flyway + JDBC,
 * no Spring context, pattern {@code PayrollPeriodLegacyMigrationIntegrationTest}).
 *
 * <p>Fixture: a database at V79 with the legacy rows of every dropped object — a locked {@code PayrollLock}, a
 * {@code BonusConfig}, an {@code ErrorDictionary} entry and its {@code ErrorLog} row, a {@code MonthlyRank} row with penalty
 * points, error rate and grade "D" (pointing at the lock), a task flagged {@code isPenalized} — plus a legacy PAID
 * {@code Payroll} row. Migrated to V85 (V80-V85 carry the lock into {@code PayrollPeriod} and the config into
 * {@code BonusTier}), everything the app reads is recorded, then V86 runs. Proves: exactly the decided objects are gone; every
 * other row and column reads back identical — the legacy PAID row, the period the lock became, the bonus tiers, the rest of
 * the rank row (its {@code payrollLockId} value too), the snapshot items, the task (its {@code updatedAt} included: DROP
 * COLUMN fires no trigger) —; retired data is archived exactly, and manual replay cannot replace the archive.
 */
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LegacyDataDropMigrationIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:18-alpine");

    private static final Timestamp OLD = Timestamp.valueOf("2026-10-01 08:00:00");
    private static final Timestamp LOCKED_AT = Timestamp.valueOf("2026-10-02 10:00:00");
    private static final String DONE = "Hoàn tất";

    /** Every table V86 must leave exactly as it was, read at V85 and again at V86. */
    private static final List<String> KEPT_TABLES = List.of("Payroll", "MonthlyBonus", "PayrollPeriod", "PayrollPeriodItem",
            "BonusTier", "Workspace", "Profile", "Invoice");

    private static final Map<String, List<Map<String, Object>>> BEFORE = new HashMap<>();
    private static final Map<String, String> ARCHIVE_BEFORE = new HashMap<>();
    private static List<Map<String, Object>> rankBefore;
    private static List<Map<String, Object>> taskBefore;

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
            exec(c, "INSERT INTO \"Profile\" (id, name, \"updatedAt\") VALUES ('prof1', 'P1', now())");
            exec(c, "INSERT INTO \"Workspace\" (id, name, \"updatedAt\", status, \"profileId\", \"cycleMonth\", \"cycleYear\") "
                    + "VALUES ('ws1', 'Tháng 9/2026', now(), 'ACTIVE', 'prof1', 9, 2026)");
            exec(c, "INSERT INTO \"Task\" (id, title, status, \"workspaceId\", \"isArchived\", \"assigneeId\", value, "
                            + "\"isPenalized\", \"completedAt\", \"createdAt\", \"updatedAt\", \"statusChangedAt\") "
                            + "VALUES ('t1', 'Legacy task', ?, 'ws1', false, 'ed1', 150, true, ?, ?, ?, ?)",
                    DONE, Timestamp.valueOf("2026-09-20 12:00:00"), OLD, OLD, OLD);
            exec(c, "INSERT INTO \"PayrollLock\" (id, month, year, \"isLocked\", \"lockedAt\", \"lockedBy\", \"workspaceId\", "
                    + "\"profileId\") VALUES ('lock1', 9, 2026, true, ?, 'admin1', 'ws1', 'prof1')", LOCKED_AT);
            exec(c, "INSERT INTO \"Payroll\" (id, \"userId\", month, year, \"baseSalary\", bonus, \"totalAmount\", status, \"paidAt\", "
                    + "\"updatedAt\", \"workspaceId\", \"profileId\") VALUES ('pay1', 'ed1', 9, 2026, 150, 15, 160, 'PAID', "
                    + "'2026-10-03 09:00', now(), 'ws1', 'prof1')");
            exec(c, "INSERT INTO \"MonthlyBonus\" (id, \"userId\", month, year, rank, revenue, \"executionTimeHours\", "
                    + "\"bonusAmount\", \"workspaceId\") VALUES ('bonus1', 'ed1', 9, 2026, 1, 150, 0, 15, 'ws1')");
            exec(c, "INSERT INTO \"MonthlyRank\" (id, \"userId\", month, year, \"workspaceId\", \"totalTasks\", \"totalPenalty\", "
                    + "\"errorRate\", rank, \"isLocked\", \"payrollLockId\", \"updatedAt\", \"profileId\") "
                    + "VALUES ('rank1', 'ed1', 9, 2026, 'ws1', 1, 7, 350, 'D', true, 'lock1', now(), 'prof1')");
            exec(c, "INSERT INTO \"BonusConfig\" (id, \"profileId\", \"top1Enabled\", \"top1Percent\", \"top2Enabled\", "
                    + "\"top2Percent\", \"top3Enabled\", \"top3Percent\", \"updatedAt\") VALUES ('bc1', 'prof1', true, 10, true, 5, "
                    + "false, 2.5, now())");
            exec(c, "INSERT INTO \"ErrorDictionary\" (id, code, description, \"updatedAt\") VALUES ('err1', 'LATE', 'late', now())");
            exec(c, "INSERT INTO \"ErrorLog\" (id, \"taskId\", \"userId\", \"errorId\", frequency, \"calculatedScore\", "
                    + "\"detectedById\", \"workspaceId\", \"profileId\") VALUES ('log1', 't1', 'ed1', 'err1', 1, 7, 'admin1', 'ws1', 'prof1')");
            exec(c, "SET session_replication_role = origin");
        }

        flyway("83").migrate();
        assertDoesNotThrow(() -> flyway("83").validate());
        try (Connection c = connect()) {
            assertEquals(300665571, one(c, "SELECT checksum FROM flyway_schema_history WHERE version = '63'"));
            assertEquals(-1850195853, one(c, "SELECT checksum FROM flyway_schema_history WHERE version = '64'"));
        }
        flyway("85").migrate();
        try (Connection c = connect()) {
            for (String table : List.of("ErrorLog", "ErrorDictionary", "PayrollLock", "BonusConfig")) {
                ARCHIVE_BEFORE.put(table, (String) one(c, "SELECT to_jsonb(source)::text FROM \"" + table + "\" source"));
            }
            ARCHIVE_BEFORE.put("MonthlyRank", (String) one(c,
                    "SELECT jsonb_build_object('id', id, 'totalPenalty', \"totalPenalty\", 'errorRate', \"errorRate\", 'rank', rank)::text FROM \"MonthlyRank\""));
            ARCHIVE_BEFORE.put("Task", (String) one(c,
                    "SELECT jsonb_build_object('id', id, 'isPenalized', \"isPenalized\")::text FROM \"Task\""));
            for (String table : KEPT_TABLES) {
                BEFORE.put(table, sorted(rows(c, "SELECT * FROM \"" + table + "\"")));
            }
            rankBefore = sorted(rows(c, "SELECT * FROM \"MonthlyRank\""));
            rankBefore.forEach(r -> {
                assertEquals("D", r.remove("rank"), "fixture sanity: the legacy grade is there before V86");
                r.remove("totalPenalty");
                r.remove("errorRate");
            });
            taskBefore = sorted(rows(c, "SELECT * FROM \"Task\""));
            taskBefore.forEach(t -> assertEquals(Boolean.TRUE, t.remove("isPenalized")));
            assertEquals(1L, count(c, "SELECT count(*) FROM \"ErrorLog\""), "fixture sanity");
        }

        // An unexpected dependent must abort the whole transaction, including the archive.
        try (Connection c = connect()) {
            exec(c, "CREATE VIEW legacy_v86_test_dependency AS SELECT * FROM \"ErrorLog\"");
        }
        assertThrows(FlywayException.class, () -> flyway("86").migrate());
        try (Connection c = connect()) {
            assertNull(one(c, "SELECT to_regclass('public.\"LegacyV86Archive\"')::text"));
            assertEquals(1L, count(c, "SELECT count(*) FROM \"ErrorLog\""));
            assertEquals(0L, count(c, "SELECT count(*) FROM flyway_schema_history WHERE version = '86'"));
            exec(c, "DROP VIEW legacy_v86_test_dependency");
        }
        flyway("86").migrate();
    }

    @Test
    void v86_dropsExactlyTheDecidedTables() throws Exception {
        try (Connection c = connect()) {
            for (String table : List.of("ErrorLog", "ErrorDictionary", "PayrollLock", "BonusConfig")) {
                assertNull(one(c, "SELECT to_regclass('public.\"" + table + "\"')::text"), table + " is dropped");
            }
            for (String table : List.of("MonthlyRank", "Payroll", "MonthlyBonus", "PayrollPeriod", "PayrollPeriodItem", "BonusTier",
                    "Task", "AuditLog")) {
                assertNotNull(one(c, "SELECT to_regclass('public.\"" + table + "\"')::text"), table + " stays");
            }
        }
    }

    @Test
    void v86_dropsThePenaltyAndGradeColumns_theirIndex_andTheLockForeignKey_only() throws Exception {
        try (Connection c = connect()) {
            assertEquals(List.of(), columns(c, "MonthlyRank", "totalPenalty", "errorRate", "rank"));
            assertEquals(List.of(), columns(c, "Task", "isPenalized"));
            assertEquals(List.of("payrollLockId"), columns(c, "MonthlyRank", "payrollLockId"), "the column is not part of the decision");
            assertEquals(0L, count(c, "SELECT count(*) FROM pg_indexes WHERE indexname = 'MonthlyRank_rank_idx'"));
            assertEquals(0L, count(c, "SELECT count(*) FROM pg_constraint WHERE conname = 'MonthlyRank_payrollLockId_fkey'"));
            // The other foreign keys of MonthlyRank stay.
            assertEquals(1L, count(c, "SELECT count(*) FROM pg_constraint WHERE conname = 'MonthlyRank_payrollPeriodId_fkey'"));
            assertEquals(1L, count(c, "SELECT count(*) FROM pg_constraint WHERE conname = 'MonthlyRank_workspaceId_fkey'"));
        }
    }

    @Test
    void v86_leavesEveryOtherRowAndColumnAsItWas() throws Exception {
        try (Connection c = connect()) {
            for (String table : KEPT_TABLES) {
                assertEquals(BEFORE.get(table), sorted(rows(c, "SELECT * FROM \"" + table + "\"")), table + " is untouched");
            }
            assertEquals(rankBefore, sorted(rows(c, "SELECT * FROM \"MonthlyRank\"")), "the rest of the rank row is untouched");
            assertEquals(taskBefore, sorted(rows(c, "SELECT * FROM \"Task\"")), "the rest of the task row is untouched");

            // What the owner needs after the cutover is still there: the legacy PAID row, the period the lock became, the tiers.
            Map<String, Object> paid = rows(c, "SELECT * FROM \"Payroll\" WHERE id = 'pay1'").get(0);
            assertEquals("PAID", paid.get("status"));
            assertEquals(0, new BigDecimal("160").compareTo((BigDecimal) paid.get("totalAmount")));
            Map<String, Object> period = rows(c, "SELECT * FROM \"PayrollPeriod\" WHERE \"workspaceId\" = 'ws1'").get(0);
            assertEquals("LOCKED", period.get("status"));
            assertEquals(LOCKED_AT, period.get("lockedAt"), "V80 carried the lock's time");
            assertEquals("admin1", period.get("lockedById"), "V80 carried who locked");
            assertEquals(period.get("id"), paid.get("payrollPeriodId"));
            assertEquals(List.of("1:true:10", "2:true:5", "3:false:2.5"),
                    rows(c, "SELECT rank, enabled, percent FROM \"BonusTier\" WHERE \"profileId\" = 'prof1' ORDER BY rank").stream()
                            .map(t -> t.get("rank") + ":" + t.get("enabled") + ":"
                                    + ((BigDecimal) t.get("percent")).stripTrailingZeros().toPlainString())
                            .toList(), "V83 copied the bonus settings");
            Map<String, Object> rank = rows(c, "SELECT * FROM \"MonthlyRank\" WHERE id = 'rank1'").get(0);
            assertEquals("lock1", rank.get("payrollLockId"), "legacy value kept, it just points nowhere now");
            assertEquals(OLD, rows(c, "SELECT \"updatedAt\" FROM \"Task\" WHERE id = 't1'").get(0).get("updatedAt"),
                    "DROP COLUMN fires no trigger: the task's last edit stays");
        }
    }

    @Test
    void v86_isRecorded_andManualReplayCannotOverwriteTheArchive() throws Exception {
        assertEquals("86", flyway("86").info().current().getVersion().getVersion());
        assertDoesNotThrow(() -> flyway("86").validate());
        String script;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("db/migration/V86__drop_legacy_unused_data.sql")) {
            assertNotNull(in);
            script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (Connection c = connect(); Statement st = c.createStatement()) {
            c.setAutoCommit(false);
            assertThrows(SQLException.class, () -> st.execute(script), "manual replay must fail without replacing the archive");
            c.rollback();
        }
    }

    @Test
    void v86_preservesEveryRetiredValueIncludingNulls() throws Exception {
        try (Connection c = connect()) {
            assertEquals(6L, count(c, "SELECT count(*) FROM \"LegacyV86Archive\""));
            for (Map.Entry<String, String> entry : ARCHIVE_BEFORE.entrySet()) {
                assertEquals(entry.getValue(), one(c, "SELECT \"rowData\"::text FROM \"LegacyV86Archive\" WHERE \"sourceTable\" = '" + entry.getKey() + "'"), entry.getKey());
            }
        }
    }

    @Test
    @Order(Integer.MAX_VALUE)
    void v83_fixtureCanReachLatestSchemaWithoutChangingArchiveOrPaidAmounts() throws Exception {
        flyway("97").migrate();
        assertDoesNotThrow(() -> flyway("97").validate());
        assertEquals("97", flyway("97").info().current().getVersion().getVersion());
        v86_preservesEveryRetiredValueIncludingNulls();
        try (Connection c = connect()) {
            assertEquals("PAID", one(c, "SELECT status FROM \"Payroll\" WHERE id = 'pay1'"));
            assertEquals(0, new BigDecimal("160").compareTo((BigDecimal) one(c,
                    "SELECT \"totalAmount\" FROM \"Payroll\" WHERE id = 'pay1'")));
            assertEquals(OLD, one(c, "SELECT \"updatedAt\" FROM \"Task\" WHERE id = 't1'"));
        }
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static List<String> columns(Connection c, String table, String... names) throws SQLException {
        List<String> found = new ArrayList<>();
        for (Map<String, Object> row : rows(c, "SELECT column_name FROM information_schema.columns WHERE table_schema = "
                + "current_schema() AND table_name = '" + table + "' ORDER BY column_name")) {
            String name = (String) row.get("column_name");
            if (List.of(names).contains(name)) {
                found.add(name);
            }
        }
        return found;
    }

    private static List<Map<String, Object>> sorted(List<Map<String, Object>> rows) {
        rows.sort(Comparator.comparing(r -> String.valueOf(r.get("id"))));
        return rows;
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

    private static long count(Connection c, String sql) throws SQLException {
        return ((Number) one(c, sql)).longValue();
    }

    private static List<Map<String, Object>> rows(Connection c, String sql) throws SQLException {
        List<Map<String, Object>> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            int n = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                Map<String, Object> row = new HashMap<>();
                for (int i = 1; i <= n; i++) {
                    row.put(rs.getMetaData().getColumnLabel(i), rs.getObject(i));
                }
                out.add(row);
            }
        }
        return out;
    }
}
