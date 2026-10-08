package xyz.hustlytasker.common.scheduling;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * OC E1a (Q-OC-17 = a, H2) — ngữ nghĩa của {@link ScheduledJobLock} trên Postgres thật, không cần Spring context.
 *
 * <p>"Instance khác" được đóng vai bằng một kết nối JDBC riêng cầm đúng khoá mà helper sẽ xin
 * ({@code pg_advisory_lock(LOCK_CLASS_ID, hashtext(tên job))}) — đó chính là thứ một container {@code api} thứ hai sẽ
 * giữ khi cùng cron nổ ở hai nơi.
 *
 * <p>Pool Hikari cố ý chỉ 2 connection: khoá rò lại trên một connection trả về pool là thứ test {@link
 * #noAdvisoryLockSurvivesOnThePooledConnection} săn — advisory lock mức session là <b>tái nhập</b> trong cùng session,
 * nên một khoá rò sẽ không chặn lượt kế tiếp tình cờ lấy lại đúng connection đó, chỉ chặn vĩnh viễn mọi connection
 * khác. Vì thế kiểm {@code pg_locks}, không kiểm "lượt sau có chạy không".
 */
@Testcontainers
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ScheduledJobLockIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static HikariDataSource dataSource;
    private static ScheduledJobLock jobLock;

    @BeforeAll
    static void setUp() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(postgres.getJdbcUrl());
        config.setUsername(postgres.getUsername());
        config.setPassword(postgres.getPassword());
        config.setMaximumPoolSize(2);
        dataSource = new HikariDataSource(config);
        jobLock = new ScheduledJobLock(dataSource);
    }

    @AfterAll
    static void tearDown() {
        dataSource.close();
    }

    @Test
    void twoConcurrentRunsOfTheSameJobExecuteExactlyOnce() throws Exception {
        AtomicInteger executions = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        CyclicBarrier start = new CyclicBarrier(2);
        List<Boolean> results = new CopyOnWriteArrayList<>();
        Runnable job = () -> {
            executions.incrementAndGet();
            await(release);
        };
        Runnable attempt = () -> {
            try {
                start.await(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            results.add(jobLock.runExclusive("oc-e1.concurrent", job));
        };

        Thread first = new Thread(attempt);
        Thread second = new Thread(attempt);
        first.start();
        second.start();

        // Lượt thua trả về NGAY (try-lock, không chờ); lượt thắng còn kẹt trong thân job tới khi `release`.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (results.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(List.of(false), results, "lượt thứ hai phải bị bỏ trong khi lượt thứ nhất còn giữ khoá");

        release.countDown();
        first.join(10_000);
        second.join(10_000);
        assertEquals(1, executions.get());
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
    }

    @Test
    void aLockHeldByAnotherInstanceSkipsTheRunWithoutExecutingIt() throws Exception {
        AtomicInteger executions = new AtomicInteger();
        try (Connection otherInstance = rawConnection()) {
            holdJobLock(otherInstance, "oc-e1.held");

            assertFalse(jobLock.runExclusive("oc-e1.held", executions::incrementAndGet));
            assertEquals(0, executions.get());

            releaseJobLock(otherInstance, "oc-e1.held");
        }
        assertTrue(jobLock.runExclusive("oc-e1.held", executions::incrementAndGet));
        assertEquals(1, executions.get());
    }

    @Test
    void anotherJobNameIsNotBlocked() throws Exception {
        try (Connection otherInstance = rawConnection()) {
            holdJobLock(otherInstance, "oc-e1.job-a");
            assertTrue(jobLock.runExclusive("oc-e1.job-b", () -> { }));
        }
    }

    @Test
    void theSingleKeyHashtextLockSpaceDoesNotCollideWithJobLocks() throws Exception {
        // 9 khoá sẵn có của repo dùng dạng MỘT số: pg_advisory_xact_lock(hashtext(key)). Cùng chuỗi, khác dạng khoá ⇒ khác khoá.
        try (Connection other = rawConnection();
             PreparedStatement ps = other.prepareStatement("SELECT pg_advisory_lock(hashtext(?))")) {
            ps.setString(1, "oc-e1.same-text");
            ps.execute();
            assertTrue(jobLock.runExclusive("oc-e1.same-text", () -> { }));
        }
    }

    @Test
    void aThrowingJobStillReleasesTheLock() throws Exception {
        IllegalStateException boom = assertThrows(IllegalStateException.class,
                () -> jobLock.runExclusive("oc-e1.throws", () -> { throw new IllegalStateException("boom"); }));
        assertEquals("boom", boom.getMessage());

        assertEquals(0, jobLocksHeld());
        try (Connection otherInstance = rawConnection()) {
            assertTrue(tryJobLock(otherInstance, "oc-e1.throws"), "khoá phải được nhả dù job ném");
        }
    }

    @Test
    void noAdvisoryLockSurvivesOnThePooledConnection() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertTrue(jobLock.runExclusive("oc-e1.pooled-" + i, () -> { }));
        }
        assertEquals(0, jobLocksHeld());
    }

    @Test
    void aDeadLockConnectionIsEvictedNotReturnedToThePool() throws Exception {
        // Thân job giết chính backend đang giữ khoá (mô phỏng mất kết nối giữa chừng) ⇒ lệnh nhả khoá hỏng. Helper không được
        // ném cho một job đã chạy xong, và pool phải còn dùng được — connection chết bị loại, không quay về pool.
        assertTrue(jobLock.runExclusive("oc-e1.dead", () -> {
            try (Connection admin = rawConnection();
                 PreparedStatement ps = admin.prepareStatement(
                         "SELECT pg_terminate_backend(pid) FROM pg_locks WHERE locktype = 'advisory' AND objsubid = 2 AND classid = ?::oid")) {
                ps.setLong(1, ScheduledJobLock.LOCK_CLASS_ID);
                ps.execute();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }));

        assertEquals(0, jobLocksHeld());
        for (int i = 0; i < 3; i++) {
            assertTrue(jobLock.runExclusive("oc-e1.after-dead", () -> { }));
        }
    }

    @Test
    void noConnectionMeansTheRunIsSkippedNotThrown() throws Exception {
        DataSource broken = mock(DataSource.class);
        when(broken.getConnection()).thenThrow(new SQLException("pool exhausted"));
        AtomicInteger executions = new AtomicInteger();

        assertFalse(new ScheduledJobLock(broken).runExclusive("oc-e1.no-connection", executions::incrementAndGet));
        assertEquals(0, executions.get());
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private static Connection rawConnection() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static void holdJobLock(Connection c, String jobName) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_lock(?, hashtext(?))")) {
            ps.setInt(1, ScheduledJobLock.LOCK_CLASS_ID);
            ps.setString(2, jobName);
            ps.execute();
        }
    }

    private static boolean tryJobLock(Connection c, String jobName) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_try_advisory_lock(?, hashtext(?))")) {
            ps.setInt(1, ScheduledJobLock.LOCK_CLASS_ID);
            ps.setString(2, jobName);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }

    private static void releaseJobLock(Connection c, String jobName) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_unlock(?, hashtext(?))")) {
            ps.setInt(1, ScheduledJobLock.LOCK_CLASS_ID);
            ps.setString(2, jobName);
            ps.execute();
        }
    }

    /** Số khoá job (dạng 2 số, classid = LOCK_CLASS_ID) đang được giữ trên toàn DB. */
    private static long jobLocksHeld() throws SQLException {
        try (Connection c = rawConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND objsubid = 2 AND classid = ?::oid AND granted")) {
            ps.setLong(1, ScheduledJobLock.LOCK_CLASS_ID);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timeout");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
