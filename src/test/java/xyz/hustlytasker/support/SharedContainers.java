package xyz.hustlytasker.support;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.lifecycle.Startables;

/**
 * N68 (D-CI-1) — MỘT Postgres + MỘT Redis cho cả JVM test, khởi động song song một lần khi lớp này được nạp.
 *
 * <p>Cố ý KHÔNG dùng {@code @Testcontainers}/{@code @Container}: hai annotation đó dừng container sau mỗi lớp test, và
 * mỗi lớp tự khai container riêng là thứ làm suite chậm (mỗi lớp một context Spring không cache được, context bị đuổi
 * khỏi cache thì đóng trên container đã chết — CI_SPEED_CHECKLIST.md §2.7). Container sống tới khi JVM tắt; Ryuk dọn.
 *
 * <p>{@code max_connections=300}: mỗi context Spring trong cache giữ một pool Hikari (mặc định 10), ~17–20 context cùng
 * sống ⇒ vượt 100 mặc định của Postgres. Nâng trần ở container thay vì thu nhỏ pool, để test tranh connection đồng thời
 * vẫn chạy như trên pool thật.
 *
 * <p>Dùng qua {@link AbstractIntegrationTest}; lớp nào cần JDBC trần thì đọc accessor ở đây.
 */
public final class SharedContainers {

    public static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            // Lệnh mặc định của PostgreSQLContainer là "postgres -c fsync=off"; withCommand thay cả dòng nên giữ lại fsync.
            .withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=300");

    public static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        Startables.deepStart(POSTGRES, REDIS).join();
    }

    private SharedContainers() {
    }

    public static String jdbcUrl() {
        return POSTGRES.getJdbcUrl();
    }

    public static String username() {
        return POSTGRES.getUsername();
    }

    public static String password() {
        return POSTGRES.getPassword();
    }

    public static String redisHost() {
        return REDIS.getHost();
    }

    public static int redisPort() {
        return REDIS.getMappedPort(6379);
    }
}
