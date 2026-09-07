package xyz.hustlytasker;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Ép Hibernate đối chiếu MỌI {@code @Entity} trong repo với schema mà Flyway vừa dựng, bằng cách
 * bật {@code ddl-auto: validate} — thứ chỉ có ở {@code application-local.yml} nên chưa từng chạy
 * trong bất kỳ lượt test nào.
 *
 * <h2>Vì sao test này tồn tại</h2>
 * P1 (2026-09-06) khai báo {@code DailyAvailability.schedule24slot} trong khi cột thật ở
 * {@code V1__baseline.sql:674} tên là {@code schedule}, và bỏ sót {@code timezone}/{@code version}
 * của {@code ScheduleException}. <b>Không một test nào đỏ vì chuyện đó</b>: các test còn lại không
 * đọc ba bảng này, và không có gì trong bộ test bắt entity phải khớp đĩa. Lỗi chỉ lộ ra khi một
 * người dùng thật gọi API — hoặc, ở đây, khi migration trùng lặp đi kèm làm chết luôn Flyway.
 *
 * <p>Đây là lá chắn <b>tự động cho code viết trong tương lai</b>, không phải test cho riêng P1:
 * mọi entity thêm về sau đều bị nó soi mà không ai phải nhớ làm gì. Cùng vai trò với
 * {@link WorkspaceScopedRepositoryTest} ở trục tenant, và nó lấp đúng vùng mù mà lá chắn kia
 * không nhìn tới (tên cột, kiểu cột, cột thiếu).
 *
 * <h2>Đọc kết quả khi test này đỏ</h2>
 * Hibernate ném {@code SchemaManagementException} kèm tên bảng/cột cụ thể. Hai cách sửa, và chọn
 * sai là cách sinh ra ca P1 vừa rồi:
 * <ul>
 *   <li><b>Bảng đã có trong baseline</b> ⇒ sửa <b>entity</b> cho khớp đĩa. ĐỪNG viết migration tạo
 *       lại bảng — {@code V16} đã làm đúng chuyện đó và giết Flyway toàn repo.</li>
 *   <li><b>Bảng thật sự mới</b> ⇒ viết migration mới, sau khi đã {@code grep} tên bảng trong
 *       {@code V1__baseline.sql} và xác nhận nó không có ở đó.</li>
 * </ul>
 */
@SpringBootTest
@Testcontainers
class SchemaEntityAlignmentTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        // Chính là mệnh đề của test. Flyway vẫn chạy trước như thường lệ; `validate` chỉ nói
        // "sau khi migrate xong, mọi entity phải khớp" — nếu không, context không dựng được.
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @MockitoBean
    JavaMailSender javaMailSender;

    /**
     * Thân test rỗng là CỐ Ý: mệnh đề nằm ở việc application context dựng được. Hibernate validate
     * chạy lúc {@code EntityManagerFactory} khởi tạo, tức trước khi dòng này chạy — entity lệch
     * schema ⇒ context đỏ ⇒ test đỏ, không cần assert nào.
     */
    @Test
    void everyEntityMatchesTheMigratedSchema() {
    }
}
