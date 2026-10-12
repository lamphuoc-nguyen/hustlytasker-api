package xyz.hustlytasker.payroll;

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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Payroll period round A — V80-V83 on the real migration chain (Flyway + JDBC, no Spring context, pattern
 * {@code SwitchOnSinceAndLegacySendsMigrationIntegrationTest}): migrate to V79, write the legacy rows a database has before
 * this release, migrate to V83, read everything back against QA-OUTPUT/KE-HOACH-KY-LUONG.md §3 and the round-A rules.
 *
 * <p>Fixture (one database for every test, migrated once):
 * <ul>
 *   <li>{@code ws_a} cycle 9/2026, {@code PayrollLock} locked, one PAID + one UNPAID {@code Payroll}, a bonus, three ranks; plus
 *       rows of August 2026 (a PAID payroll, a rank) — another month in the same workspace; tasks: completed (project in a
 *       Sub-folder / brand / archived), in progress, cancelled+archived, completed without editor;</li>
 *   <li>{@code ws_b} no cycle ("Period 1"), with rank rows of July and June 2026 (two months: no cycle can be derived);</li>
 *   <li>{@code ws_c} cycle 10/2026 with an UNLOCKED {@code PayrollLock} row; {@code ws_d} cycle 11/2026, soft-deleted, a PAID
 *       payroll but no lock; {@code ws_e} half a cycle (month only) -> "Period 1";</li>
 *   <li>a task without workspace; a payout currency; one {@code BonusConfig};</li>
 *   <li>review fixes (ka-final): {@code ws_a} tasks completed after ed1's payment (cut-off), {@code ws_f} no cycle columns but
 *       a legacy-style name "04 / 2026", {@code ws_g} no cycle but rows of one month only, {@code ws_h} cycle 5/2026 with
 *       payments and ranks keyed 0/0 (two of them clash with a row of the own cycle), {@code ws_i} cycle 4/2026 whose lock
 *       and payment are both keyed 0/0.</li>
 * </ul>
 */
@Testcontainers
class PayrollPeriodLegacyMigrationIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final Timestamp OLD = Timestamp.valueOf("2026-10-01 08:00:00");
    private static final String DONE = "Hoàn tất";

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
    static void migrateLegacyDatabase() throws Exception {
        flyway("79").migrate();
        try (Connection c = connect()) {
            // Fixture rows only: users and other referenced rows are not what this test is about.
            exec(c, "SET session_replication_role = replica");
            exec(c, "INSERT INTO \"Profile\" (id, name, \"updatedAt\") VALUES ('prof1', 'P1', now()), ('prof2', 'P2', now())");
            workspace(c, "ws_a", "prof1", 9, 2026, "ACTIVE");
            workspace(c, "ws_b", "prof1", null, null, "ACTIVE");
            workspace(c, "ws_c", "prof2", 10, 2026, "ACTIVE");
            workspace(c, "ws_d", "prof2", 11, 2026, "SOFT_DELETED");
            workspace(c, "ws_e", "prof2", 5, null, "ACTIVE");
            namedWorkspace(c, "ws_f", "Lương 04 / 2026", "prof2", null, null);
            namedWorkspace(c, "ws_g", "Free name", "prof2", null, null);
            namedWorkspace(c, "ws_h", "Tháng 5/2026", "prof2", 5, 2026);
            namedWorkspace(c, "ws_i", "Tháng 4/2026", "prof2", 4, 2026);
            exec(c, "INSERT INTO \"Client\" (id, name, \"parentId\", \"updatedAt\", \"profileId\") VALUES "
                    + "(901, 'Ronda', NULL, now(), 'prof1'), (902, 'Launch', 901, now(), 'prof1')");
            exec(c, "INSERT INTO \"ProjectFolder\" (id, \"workspaceId\", \"clientId\", name) VALUES ('f_edit', 'ws_a', 902, 'Edit')");

            task(c, "t_a_project", DONE, "ws_a", false, "ed1", "100", 902, "f_edit");
            task(c, "t_a_brand", DONE, "ws_a", false, "ed2", "200", 901, null);
            task(c, "t_a_archived", DONE, "ws_a", true, "ed1", "50", null, null);
            task(c, "t_a_progress", "Đang thực hiện", "ws_a", false, "ed1", "70", null, null);
            task(c, "t_a_cancelled", "Đã huỷ", "ws_a", true, "ed2", "30", null, null);
            task(c, "t_a_noeditor", DONE, "ws_a", false, null, "40", null, null);
            task(c, "t_b", DONE, "ws_b", false, "ed1", "10", null, null);
            task(c, "t_c", DONE, "ws_c", false, "ed1", "10", null, null);
            task(c, "t_d", DONE, "ws_d", true, "ed2", "15", null, null);
            task(c, "t_e", DONE, "ws_e", false, "ed2", "15", null, null);
            task(c, "t_nows", DONE, null, false, "ed2", "15", null, null);
            // Cut-off: ed1 was paid for September on 2026-10-03 09:00; ed2 has no PAID row.
            taskCompletedAt(c, "t_a_late", "ws_a", "ed1", "60", "2026-10-05 12:00:00");
            taskCompletedAt(c, "t_a_late_ed2", "ws_a", "ed2", "25", "2026-10-06 12:00:00");
            taskCompletedAt(c, "t_a_nodate", "ws_a", "ed1", "5", null);
            task(c, "t_f", DONE, "ws_f", false, "ed1", "70", null, null);
            task(c, "t_g", DONE, "ws_g", false, "ed1", "80", null, null);
            task(c, "t_h1", DONE, "ws_h", false, "ed1", "100", null, null);
            task(c, "t_h2", DONE, "ws_h", false, "ed2", "200", null, null);
            task(c, "t_i", DONE, "ws_i", false, "ed1", "300", null, null);
            exec(c, "UPDATE \"Task\" SET \"editorCurrency\" = 'USD', \"editorAmount\" = 8 WHERE id = 't_a_brand'");

            exec(c, "INSERT INTO \"PayrollLock\" (id, month, year, \"isLocked\", \"lockedAt\", \"lockedBy\", \"workspaceId\") VALUES "
                    + "('lock_a9', 9, 2026, true, '2026-10-02 10:00', 'admin1', 'ws_a'), "
                    + "('lock_c10', 10, 2026, false, '2026-10-02 10:00', 'admin1', 'ws_c'), "
                    + "('lock_g3', 3, 2026, false, '2026-04-02 10:00', 'admin1', 'ws_g'), "
                    + "('lock_h5', 5, 2026, true, '2026-06-01 10:00', 'admin1', 'ws_h'), "
                    + "('lock_i00', 0, 0, true, '2026-05-01 10:00', 'admin2', 'ws_i')");
            payroll(c, "pay_a9_ed1", "ed1", 9, 2026, "ws_a", "PAID", "2026-10-03 09:00");
            payroll(c, "pay_a9_ed2", "ed2", 9, 2026, "ws_a", "UNPAID", null);
            payroll(c, "pay_a8_ed1", "ed1", 8, 2026, "ws_a", "PAID", "2026-09-03 09:00");
            payroll(c, "pay_d11_ed2", "ed2", 11, 2026, "ws_d", "PAID", "2026-11-30 09:00");
            payroll(c, "pay_f4_ed1", "ed1", 4, 2026, "ws_f", "PAID", "2026-09-25 09:00");
            payroll(c, "pay_h00_ed1", "ed1", 0, 0, "ws_h", "PAID", "2026-09-25 09:00");
            payroll(c, "pay_h00_ed2", "ed2", 0, 0, "ws_h", "PAID", "2026-09-25 09:00");
            payroll(c, "pay_h5_ed3", "ed3", 5, 2026, "ws_h", "PAID", "2026-09-25 09:00");
            payroll(c, "pay_h00_ed3", "ed3", 0, 0, "ws_h", "PAID", "2026-09-26 09:00");   // clashes with pay_h5_ed3
            payroll(c, "pay_i00_ed1", "ed1", 0, 0, "ws_i", "PAID", "2026-09-25 09:00");
            exec(c, "INSERT INTO \"MonthlyBonus\" (id, \"userId\", month, year, rank, revenue, \"executionTimeHours\", "
                    + "\"bonusAmount\", \"workspaceId\") VALUES ('bonus_a9_ed1', 'ed1', 9, 2026, 1, 150, 0, 15, 'ws_a')");
            rank(c, "rank_a9_ed1", "ed1", 9, 2026, "ws_a");
            rank(c, "rank_a9_ed2", "ed2", 9, 2026, "ws_a");
            rank(c, "rank_a9_ed3", "ed3", 9, 2026, "ws_a");
            rank(c, "rank_a8_ed1", "ed1", 8, 2026, "ws_a");
            rank(c, "rank_b7_ed1", "ed1", 7, 2026, "ws_b");
            rank(c, "rank_b6_ed2", "ed2", 6, 2026, "ws_b");
            rank(c, "rank_g3_ed1", "ed1", 3, 2026, "ws_g");
            rank(c, "rank_h00_ed1", "ed1", 0, 0, "ws_h");
            rank(c, "rank_h5_ed2", "ed2", 5, 2026, "ws_h");
            rank(c, "rank_h00_ed2", "ed2", 0, 0, "ws_h");                                  // clashes with rank_h5_ed2
            exec(c, "INSERT INTO \"PayoutCurrency\" (id, \"workspaceId\", \"userId\", currency) VALUES ('pc_ed2', 'ws_a', 'ed2', 'USD')");
            exec(c, "INSERT INTO \"BonusConfig\" (id, \"profileId\", \"top1Enabled\", \"top1Percent\", \"top2Enabled\", "
                    + "\"top2Percent\", \"top3Enabled\", \"top3Percent\", \"updatedAt\") VALUES ('bc1', 'prof1', true, 10, true, 5, false, 2.5, now())");
            exec(c, "SET session_replication_role = origin");
        }

        flyway("83").migrate();
    }

    @Test
    void v80_givesEveryWorkspaceItsOwnEnglishNamedPeriod_andAnExtraOneForRowsOfAnotherMonth() throws Exception {
        try (Connection c = connect()) {
            Map<String, Map<String, Object>> periods = periodsByKey(c);
            assertEquals(List.of("ws_a|August 2026", "ws_a|September 2026", "ws_b|July 2026", "ws_b|June 2026", "ws_b|Period 1",
                    "ws_c|October 2026", "ws_d|November 2026", "ws_e|Period 1", "ws_f|April 2026", "ws_g|March 2026",
                    "ws_h|May 2026", "ws_h|Period 0/0", "ws_i|April 2026"), periods.keySet().stream().sorted().toList());

            assertPeriod(periods.get("ws_a|September 2026"), "LOCKED", 9, 2026);
            assertEquals(Timestamp.valueOf("2026-10-02 10:00:00"), periods.get("ws_a|September 2026").get("lockedAt"));
            assertEquals("admin1", periods.get("ws_a|September 2026").get("lockedById"));
            // Rows of August in the same workspace: their own legacy period, LOCKED because it holds a PAID row (no lock row).
            assertPeriod(periods.get("ws_a|August 2026"), "LOCKED", 8, 2026);
            assertEquals(Timestamp.valueOf("2026-09-03 09:00:00"), periods.get("ws_a|August 2026").get("lockedAt"));
            assertNull(periods.get("ws_a|August 2026").get("lockedById"));
            assertPeriod(periods.get("ws_b|Period 1"), "OPEN", null, null);
            assertPeriod(periods.get("ws_b|July 2026"), "OPEN", 7, 2026);
            assertPeriod(periods.get("ws_b|June 2026"), "OPEN", 6, 2026);
            assertPeriod(periods.get("ws_c|October 2026"), "OPEN", 10, 2026);          // lock row with isLocked = false
            assertPeriod(periods.get("ws_d|November 2026"), "LOCKED", 11, 2026);       // PAID without lock: at least LOCKED
            assertPeriod(periods.get("ws_e|Period 1"), "OPEN", null, null);             // half a cycle = no cycle
            assertTrue(periods.values().stream().noneMatch(p -> "CLOSED".equals(p.get("status"))), "never CLOSED");
            assertTrue(periods.values().stream().noneMatch(p -> "OPEN".equals(p.get("status")) && p.get("lockedAt") != null));

            assertEquals("prof1", periods.get("ws_a|September 2026").get("profileId"));
            // The workspace's own period is the newest: extra legacy periods were created before it.
            assertTrue(((Timestamp) periods.get("ws_a|September 2026").get("createdAt"))
                    .after((Timestamp) periods.get("ws_a|August 2026").get("createdAt")));
            assertTrue(((Timestamp) periods.get("ws_b|Period 1").get("createdAt"))
                    .after((Timestamp) periods.get("ws_b|July 2026").get("createdAt")));
            // Deterministic ids: md5 of workspace + cycle (what ka-preview.sql computes).
            assertEquals(one(c, "SELECT md5('PayrollPeriod:ws_a:2026:9')::uuid::text"), periods.get("ws_a|September 2026").get("id"));
            assertEquals(one(c, "SELECT md5('PayrollPeriod:ws_b:-:-')::uuid::text"), periods.get("ws_b|Period 1").get("id"));
        }
    }

    /** Review fix (ka-final): the own cycle the legacy app used when the cycle columns are empty; 0/0 is the own cycle. */
    @Test
    void v80_derivesTheOwnCycleFromTheLegacyNameOrTheOnlyMonth_andTreatsZeroZeroAsTheOwnCycle() throws Exception {
        try (Connection c = connect()) {
            Map<String, Map<String, Object>> periods = periodsByKey(c);
            // "04 / 2026" in the name (no cycle columns): the legacy app's extractPayrollCycle key — LOCKED by its PAID row.
            assertPeriod(periods.get("ws_f|April 2026"), "LOCKED", 4, 2026);
            assertEquals(Timestamp.valueOf("2026-09-25 09:00:00"), periods.get("ws_f|April 2026").get("lockedAt"));
            assertEquals(one(c, "SELECT md5('PayrollPeriod:ws_f:2026:4')::uuid::text"), periods.get("ws_f|April 2026").get("id"));
            // No cycle, no matching name, every legacy row of ONE month: that month (its lock row is not locked -> OPEN).
            assertPeriod(periods.get("ws_g|March 2026"), "OPEN", 3, 2026);
            // 0/0 rows are the own cycle: ws_h keeps its own lock; ws_i's lock and payment both at 0/0 make April LOCKED.
            assertPeriod(periods.get("ws_h|May 2026"), "LOCKED", 5, 2026);
            assertEquals(Timestamp.valueOf("2026-06-01 10:00:00"), periods.get("ws_h|May 2026").get("lockedAt"));
            assertPeriod(periods.get("ws_i|April 2026"), "LOCKED", 4, 2026);
            assertEquals(Timestamp.valueOf("2026-05-01 10:00:00"), periods.get("ws_i|April 2026").get("lockedAt"));
            assertEquals("admin2", periods.get("ws_i|April 2026").get("lockedById"));
            // Only the clashing 0/0 rows (a 2nd PAID row / a 2nd rank of one editor) get a period of their own, LOCKED (PAID).
            assertPeriod(periods.get("ws_h|Period 0/0"), "LOCKED", 0, 0);
            assertTrue(((Timestamp) periods.get("ws_h|May 2026").get("createdAt"))
                    .after((Timestamp) periods.get("ws_h|Period 0/0").get("createdAt")), "the own period stays the newest");

            Map<String, String> periodOfTask = new HashMap<>();
            for (Map<String, Object> row : rows(c, "SELECT t.id, p.\"workspaceId\" || '|' || p.name AS period FROM \"Task\" t "
                    + "JOIN \"PayrollPeriod\" p ON p.id = t.\"payrollPeriodId\"")) {
                periodOfTask.put((String) row.get("id"), (String) row.get("period"));
            }
            assertEquals("ws_f|April 2026", periodOfTask.get("t_f"));
            assertEquals("ws_g|March 2026", periodOfTask.get("t_g"));
            assertEquals("ws_h|May 2026", periodOfTask.get("t_h1"));
            assertEquals("ws_i|April 2026", periodOfTask.get("t_i"));

            Map<String, String> linked = new HashMap<>();
            for (String table : List.of("Payroll", "MonthlyRank")) {
                for (Map<String, Object> row : rows(c, "SELECT r.id, p.\"workspaceId\" || '|' || p.name AS period FROM \"" + table
                        + "\" r JOIN \"PayrollPeriod\" p ON p.id = r.\"payrollPeriodId\"")) {
                    linked.put((String) row.get("id"), (String) row.get("period"));
                }
            }
            assertEquals("ws_f|April 2026", linked.get("pay_f4_ed1"));
            assertEquals("ws_g|March 2026", linked.get("rank_g3_ed1"));
            assertEquals("ws_h|May 2026", linked.get("pay_h00_ed1"));
            assertEquals("ws_h|May 2026", linked.get("pay_h00_ed2"));
            assertEquals("ws_h|May 2026", linked.get("pay_h5_ed3"));
            assertEquals("ws_h|Period 0/0", linked.get("pay_h00_ed3"));
            assertEquals("ws_h|May 2026", linked.get("rank_h00_ed1"));
            assertEquals("ws_h|May 2026", linked.get("rank_h5_ed2"));
            assertEquals("ws_h|Period 0/0", linked.get("rank_h00_ed2"));
            assertEquals("ws_i|April 2026", linked.get("pay_i00_ed1"));
            // Legacy keys kept as they were (nothing rewritten); V80's helper table is gone.
            assertEquals(0, one(c, "SELECT month FROM \"Payroll\" WHERE id = 'pay_h00_ed1'"));
            assertNull(one(c, "SELECT to_regclass('\"PayrollPeriodLegacyLink\"')::text"));
        }
    }

    @Test
    void v80_putsEveryTaskOfAWorkspaceIntoItsOwnPeriod_archivedAndCancelledIncluded_withoutTouchingTheTask() throws Exception {
        try (Connection c = connect()) {
            Map<String, String> periodOfTask = new HashMap<>();
            for (Map<String, Object> row : rows(c, "SELECT t.id, p.name, p.\"workspaceId\", t.\"updatedAt\", t.version FROM \"Task\" t "
                    + "LEFT JOIN \"PayrollPeriod\" p ON p.id = t.\"payrollPeriodId\"")) {
                periodOfTask.put((String) row.get("id"), row.get("workspaceId") + "|" + row.get("name"));
                assertEquals(OLD, row.get("updatedAt"), "the backfill is not an edit: " + row.get("id"));
                assertEquals(0, row.get("version"), "no version bump: " + row.get("id"));
            }
            for (String id : List.of("t_a_project", "t_a_brand", "t_a_archived", "t_a_progress", "t_a_cancelled", "t_a_noeditor")) {
                assertEquals("ws_a|September 2026", periodOfTask.get(id), id);
            }
            assertEquals("ws_b|Period 1", periodOfTask.get("t_b"));
            assertEquals("ws_a|September 2026", periodOfTask.get("t_a_late"));
            assertEquals("ws_c|October 2026", periodOfTask.get("t_c"));
            assertEquals("ws_d|November 2026", periodOfTask.get("t_d"));
            assertEquals("ws_e|Period 1", periodOfTask.get("t_e"));
            assertEquals("null|null", periodOfTask.get("t_nows"), "a task without workspace has no period");
            assertEquals(0L, count(c, "SELECT count(*) FROM \"Task\" t JOIN \"PayrollPeriod\" p ON p.id = t.\"payrollPeriodId\" "
                    + "WHERE p.\"legacyMonth\" IS NOT NULL AND p.name IN ('August 2026', 'July 2026', 'June 2026', 'Period 0/0')"),
                    "extra periods hold no task");

            // FK RESTRICT: a period holding tasks cannot be deleted.
            assertThrows(SQLException.class, () -> exec(c, "DELETE FROM \"PayrollPeriod\" WHERE name = 'October 2026'"));
        }
    }

    @Test
    void v81_linksEveryLegacyPayrollBonusAndRankRow_dropsTheOldKeys_andKeysByPeriod() throws Exception {
        try (Connection c = connect()) {
            assertEquals(0L, count(c, "SELECT count(*) FROM \"Payroll\" WHERE \"payrollPeriodId\" IS NULL"));
            assertEquals(0L, count(c, "SELECT count(*) FROM \"MonthlyBonus\" WHERE \"payrollPeriodId\" IS NULL"));
            assertEquals(0L, count(c, "SELECT count(*) FROM \"MonthlyRank\" WHERE \"payrollPeriodId\" IS NULL"));
            Map<String, String> linked = new HashMap<>();
            for (String table : List.of("Payroll", "MonthlyBonus", "MonthlyRank")) {
                for (Map<String, Object> row : rows(c, "SELECT r.id, p.\"workspaceId\" || '|' || p.name AS period FROM \"" + table + "\" r "
                        + "JOIN \"PayrollPeriod\" p ON p.id = r.\"payrollPeriodId\"")) {
                    linked.put((String) row.get("id"), (String) row.get("period"));
                }
            }
            assertEquals("ws_a|September 2026", linked.get("pay_a9_ed1"));
            assertEquals("ws_a|September 2026", linked.get("pay_a9_ed2"));
            assertEquals("ws_a|August 2026", linked.get("pay_a8_ed1"));
            assertEquals("ws_d|November 2026", linked.get("pay_d11_ed2"));
            assertEquals("ws_a|September 2026", linked.get("bonus_a9_ed1"));
            assertEquals("ws_a|September 2026", linked.get("rank_a9_ed3"));
            assertEquals("ws_a|August 2026", linked.get("rank_a8_ed1"));
            assertEquals("ws_b|July 2026", linked.get("rank_b7_ed1"));
            // Legacy month/year kept; computedBase unknown on legacy rows.
            assertEquals(9, one(c, "SELECT month FROM \"Payroll\" WHERE id = 'pay_a9_ed1'"));
            assertNull(one(c, "SELECT \"computedBase\" FROM \"Payroll\" WHERE id = 'pay_a9_ed1'"));

            for (String gone : List.of("Payroll_userId_month_year_workspaceId_key", "MonthlyBonus_userId_month_year_workspaceId_key",
                    "MonthlyRank_userId_month_year_workspaceId_key", "PayrollLock_month_year_workspaceId_key")) {
                assertEquals(0L, count(c, "SELECT count(*) FROM pg_indexes WHERE indexname = '" + gone + "'"), gone);
            }
            assertEquals(Boolean.TRUE, one(c, "SELECT convalidated FROM pg_constraint WHERE conname = 'Payroll_status_check'"));

            String september = (String) one(c, "SELECT id FROM \"PayrollPeriod\" WHERE \"workspaceId\" = 'ws_a' AND name = 'September 2026'");
            c.setAutoCommit(false);
            try {
                // Users are fixture ids (no FK triggers); unique indexes and CHECKs are still enforced in replica mode.
                exec(c, "SET session_replication_role = replica");
                // REVERTED rows stay beside the PAID one (Q5=A) and month/year may be null now…
                exec(c, "UPDATE \"Payroll\" SET status = 'REVERTED', \"revertedAt\" = now(), \"revertedById\" = 'admin1', "
                        + "\"revertReason\" = 'wrong' WHERE id = 'pay_a9_ed1'");
                exec(c, "INSERT INTO \"Payroll\" (id, \"userId\", \"payrollPeriodId\", \"baseSalary\", bonus, \"totalAmount\", status, "
                        + "\"paidAt\", \"updatedAt\", \"workspaceId\", \"computedBase\") VALUES ('pay_new', 'ed1', ?, 150, 15, 165, 'PAID', "
                        + "now(), now(), 'ws_a', 150)", september);
                // …but a second PAID row of the same editor in the same period is refused.
                SQLException secondPaid = assertThrows(SQLException.class, () -> exec(c, "INSERT INTO \"Payroll\" (id, \"userId\", "
                        + "\"payrollPeriodId\", \"baseSalary\", bonus, \"totalAmount\", status, \"updatedAt\", \"workspaceId\") "
                        + "VALUES ('pay_twice', 'ed1', ?, 1, 0, 1, 'PAID', now(), 'ws_a')", september));
                assertTrue(secondPaid.getMessage().contains("Payroll_payrollPeriodId_userId_paid_key"), secondPaid.getMessage());
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
            c.setAutoCommit(false);
            try {
                // REVERTED needs revertedAt; a base other than the computed one needs a reason (1607).
                assertThrows(SQLException.class, () -> exec(c, "UPDATE \"Payroll\" SET status = 'REVERTED' WHERE id = 'pay_a9_ed2'"));
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
            c.setAutoCommit(false);
            try {
                assertThrows(SQLException.class, () -> exec(c, "UPDATE \"Payroll\" SET \"computedBase\" = 1 WHERE id = 'pay_a9_ed2'"));
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
    }

    @Test
    void v82_rebuildsTheSnapshotOfLockedLegacyPeriodsOnly_andFillsTheirRanks() throws Exception {
        try (Connection c = connect()) {
            Map<String, Map<String, Object>> items = new LinkedHashMap<>();
            for (Map<String, Object> row : rows(c, "SELECT i.*, p.\"workspaceId\" || '|' || p.name AS period FROM \"PayrollPeriodItem\" i "
                    + "JOIN \"PayrollPeriod\" p ON p.id = i.\"payrollPeriodId\" ORDER BY i.\"taskId\"")) {
                items.put((String) row.get("taskId"), row);
            }
            // LOCKED September: the completed tasks with an editor, archived included; no in-progress, cancelled or editor-less;
            // ed1 was paid on 2026-10-03 09:00, so their task completed on 10-05 stays out (no completedAt = before); ed2 has no
            // PAID row and keeps the one completed on 10-06. LOCKED November (soft-deleted workspace): its archived completed
            // task. The LOCKED own periods of ws_f / ws_h / ws_i: their tasks. OPEN periods: nothing.
            assertEquals(List.of("t_a_archived", "t_a_brand", "t_a_late_ed2", "t_a_nodate", "t_a_project", "t_d", "t_f", "t_h1",
                    "t_h2", "t_i"), items.keySet().stream().sorted().toList());
            assertEquals("ws_h|May 2026", items.get("t_h1").get("period"));
            assertEquals("ws_i|April 2026", items.get("t_i").get("period"));
            // The FK of "sourceItemId" has an index its referential check can use (a delete never scans the table).
            assertEquals(1L, count(c, "SELECT count(*) FROM pg_indexes WHERE indexname = 'PayrollPeriodItem_sourceItemId_idx'"));

            Map<String, Object> project = items.get("t_a_project");
            assertEquals("ws_a|September 2026", project.get("period"));
            assertEquals("ws_a", project.get("workspaceId"));
            assertEquals("TASK", project.get("kind"));
            assertEquals("ed1", project.get("assigneeId"));
            assertEquals(0, new BigDecimal("100").compareTo((BigDecimal) project.get("valueVnd")));
            assertEquals(902, project.get("clientId"));
            assertEquals("Launch", project.get("clientName"));
            assertEquals("Ronda", project.get("brandName"));
            assertEquals("Launch", project.get("projectName"));
            assertEquals("f_edit", project.get("projectFolderId"));
            assertEquals("Edit", project.get("projectFolderName"));
            assertEquals(Timestamp.valueOf("2026-09-20 12:00:00"), project.get("completedAt"));
            assertEquals(Boolean.TRUE, project.get("reconstructed"));
            assertEquals(one(c, "SELECT md5('PayrollPeriodItem:TASK:t_a_project')::uuid::text"), project.get("id"));

            Map<String, Object> brand = items.get("t_a_brand");
            assertEquals("Ronda", brand.get("clientName"));
            assertEquals("Ronda", brand.get("brandName"));
            assertNull(brand.get("projectName"));
            assertEquals("USD", brand.get("editorCurrency"));
            assertEquals(0, new BigDecimal("8").compareTo((BigDecimal) brand.get("editorAmount")));
            assertNull(items.get("t_a_archived").get("brandName"));
            assertEquals("ws_d|November 2026", items.get("t_d").get("period"));

            Map<String, Object[]> ranks = new HashMap<>();
            for (Map<String, Object> row : rows(c, "SELECT id, \"baseVnd\", \"payoutCurrency\" FROM \"MonthlyRank\"")) {
                ranks.put((String) row.get("id"), new Object[]{row.get("baseVnd"), row.get("payoutCurrency")});
            }
            assertEquals(0, new BigDecimal("155").compareTo((BigDecimal) ranks.get("rank_a9_ed1")[0]));   // 100 + 50 (archived) + 5
            assertEquals("VND", ranks.get("rank_a9_ed1")[1]);
            assertEquals(0, new BigDecimal("225").compareTo((BigDecimal) ranks.get("rank_a9_ed2")[0]));   // 200 + 25
            assertEquals("USD", ranks.get("rank_a9_ed2")[1]);                                             // their payout currency
            assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) ranks.get("rank_a9_ed3")[0]));       // penalty-only editor
            assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) ranks.get("rank_a8_ed1")[0]));       // LOCKED, no tasks
            assertNull(ranks.get("rank_b7_ed1")[0], "OPEN period: no snapshot, nothing to fill");
            assertNull(ranks.get("rank_b7_ed1")[1]);
            assertEquals(0, new BigDecimal("100").compareTo((BigDecimal) ranks.get("rank_h00_ed1")[0]));   // 0/0 row in May
            assertEquals(0, new BigDecimal("200").compareTo((BigDecimal) ranks.get("rank_h5_ed2")[0]));
            assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) ranks.get("rank_h00_ed2")[0]));       // Period 0/0: no task

            // A task is paid in ONE period: a second TASK item for it is refused.
            SQLException twice = assertThrows(SQLException.class, () -> exec(c, "INSERT INTO \"PayrollPeriodItem\" (id, "
                    + "\"payrollPeriodId\", \"workspaceId\", kind, \"taskId\", \"assigneeId\", \"valueVnd\") SELECT 'again', id, "
                    + "\"workspaceId\", 'TASK', 't_a_project', 'ed1', 1 FROM \"PayrollPeriod\" WHERE name = 'August 2026'"));
            assertTrue(twice.getMessage().contains("PayrollPeriodItem_taskId_task_key"), twice.getMessage());
        }
    }

    @Test
    void v83_turnsEachBonusConfigIntoThreeTiers() throws Exception {
        try (Connection c = connect()) {
            List<Map<String, Object>> tiers = rows(c, "SELECT \"profileId\", rank, enabled, percent FROM \"BonusTier\" ORDER BY \"profileId\", rank");
            assertEquals(3, tiers.size());
            assertTier(tiers.get(0), 1, true, "10");
            assertTier(tiers.get(1), 2, true, "5");
            assertTier(tiers.get(2), 3, false, "2.5");
            assertTrue(tiers.stream().allMatch(t -> "prof1".equals(t.get("profileId"))));
            assertEquals(Boolean.TRUE, one(c, "SELECT convalidated FROM pg_constraint WHERE conname = 'BonusTier_percent_check'"));
            assertEquals(1L, count(c, "SELECT count(*) FROM \"BonusConfig\""), "BonusConfig kept for rollback");
            assertThrows(SQLException.class, () -> exec(c, "INSERT INTO \"BonusTier\" (id, \"profileId\", rank) VALUES ('x', 'prof1', 11)"));
            assertFalse(rows(c, "SELECT 1 FROM \"BonusTier\" WHERE rank = 11").iterator().hasNext());
        }
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static void assertPeriod(Map<String, Object> period, String status, Integer legacyMonth, Integer legacyYear) {
        assertNotNull(period);
        assertEquals(status, period.get("status"), String.valueOf(period.get("name")));
        assertEquals(legacyMonth, period.get("legacyMonth"));
        assertEquals(legacyYear, period.get("legacyYear"));
        assertEquals(0, period.get("version"));
        assertNotNull(period.get("openedAt"));
        if ("LOCKED".equals(status)) {
            assertNotNull(period.get("lockedAt"));
        }
    }

    private static void assertTier(Map<String, Object> tier, int rank, boolean enabled, String percent) {
        assertEquals(rank, tier.get("rank"));
        assertEquals(enabled, tier.get("enabled"));
        assertEquals(0, new BigDecimal(percent).compareTo((BigDecimal) tier.get("percent")));
    }

    private static Map<String, Map<String, Object>> periodsByKey(Connection c) throws SQLException {
        Map<String, Map<String, Object>> byKey = new HashMap<>();
        for (Map<String, Object> row : rows(c, "SELECT * FROM \"PayrollPeriod\"")) {
            byKey.put(row.get("workspaceId") + "|" + row.get("name"), row);
        }
        return byKey;
    }

    private static void workspace(Connection c, String id, String profileId, Integer month, Integer year, String status)
            throws SQLException {
        exec(c, "INSERT INTO \"Workspace\" (id, name, \"updatedAt\", status, \"profileId\", \"cycleMonth\", \"cycleYear\") "
                + "VALUES (?, ?, now(), ?, ?, ?, ?)", id, "WS " + id, status, profileId, month, year);
    }

    private static void namedWorkspace(Connection c, String id, String name, String profileId, Integer month, Integer year)
            throws SQLException {
        exec(c, "INSERT INTO \"Workspace\" (id, name, \"updatedAt\", status, \"profileId\", \"cycleMonth\", \"cycleYear\") "
                + "VALUES (?, ?, now(), 'ACTIVE', ?, ?, ?)", id, name, profileId, month, year);
    }

    private static void taskCompletedAt(Connection c, String id, String workspaceId, String assigneeId, String value,
                                        String completedAt) throws SQLException {
        exec(c, "INSERT INTO \"Task\" (id, title, status, \"workspaceId\", \"isArchived\", \"assigneeId\", value, "
                        + "\"completedAt\", \"createdAt\", \"updatedAt\", \"statusChangedAt\") VALUES (?, ?, ?, ?, false, ?, ?, ?, ?, ?, ?)",
                id, "Task " + id, DONE, workspaceId, assigneeId, new BigDecimal(value),
                completedAt == null ? null : Timestamp.valueOf(completedAt), OLD, OLD, OLD);
    }

    private static void task(Connection c, String id, String status, String workspaceId, boolean archived, String assigneeId,
                             String value, Integer clientId, String folderId) throws SQLException {
        // session_replication_role = replica: no trigger stamps these columns, so the fixture sets them itself.
        exec(c, "INSERT INTO \"Task\" (id, title, status, \"workspaceId\", \"isArchived\", \"assigneeId\", value, \"clientId\", "
                        + "\"projectFolderId\", \"completedAt\", \"createdAt\", \"updatedAt\", \"statusChangedAt\") "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, "Task " + id, status, workspaceId, archived, assigneeId, new BigDecimal(value), clientId, folderId,
                DONE.equals(status) ? Timestamp.valueOf("2026-09-20 12:00:00") : null, OLD, OLD, OLD);
    }

    private static void payroll(Connection c, String id, String userId, int month, int year, String workspaceId, String status,
                                String paidAt) throws SQLException {
        exec(c, "INSERT INTO \"Payroll\" (id, \"userId\", month, year, \"baseSalary\", bonus, \"totalAmount\", status, \"paidAt\", "
                        + "\"updatedAt\", \"workspaceId\") VALUES (?, ?, ?, ?, 150, 15, 165, ?, ?, now(), ?)",
                id, userId, month, year, status, paidAt == null ? null : Timestamp.valueOf(paidAt + ":00"), workspaceId);
    }

    private static void rank(Connection c, String id, String userId, int month, int year, String workspaceId) throws SQLException {
        exec(c, "INSERT INTO \"MonthlyRank\" (id, \"userId\", month, year, \"workspaceId\", rank, \"updatedAt\") "
                + "VALUES (?, ?, ?, ?, ?, 'UNRANKED', now())", id, userId, month, year, workspaceId);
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
