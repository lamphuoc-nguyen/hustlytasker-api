package xyz.hustlytasker.portal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * P7 F1 / {@code P7-15} — chứng minh {@code AuditLogService.record} thật sự chạy trong một transaction
 * VẬT LÝ riêng ({@code REQUIRES_NEW}), chứ không chỉ mang một annotation.
 *
 * <h2>Vì sao phải có test này, và vì sao nó phải trông "ngược đời"</h2>
 * {@code P7-15} là loại lỗi mà <b>không tầng test nào bên dưới nhìn thấy</b>: một {@code try/catch} quanh
 * lượt ghi audit <i>trông</i> giống nhau dù nó có tác dụng hay không. Sự khác biệt chỉ hiện ra ở ranh giới
 * transaction — thứ chỉ tồn tại khi có một transaction thật, trên một database thật.
 *
 * <p>Nên test này khẳng định đúng cái <b>đánh đổi</b> mà chủ dự án đã chọn (2026-09-03), chứ không khẳng
 * định một hành vi "đẹp": <b>dòng audit PHẢI sống sót khi transaction của caller rollback.</b> Đọc thoáng
 * qua thì đó nghe như một bug — một dòng nhật ký cho việc chưa từng xảy ra. Nó là giá phải trả để lượt ghi
 * audit không bao giờ chặn được nghiệp vụ, và nó được ghim ở đây <b>chính để không ai "sửa" nó</b>.
 *
 * <p>Nếu ai đó bỏ {@code REQUIRES_NEW}, test này đỏ ngay — và đó là toàn bộ mục đích: không có nó, việc
 * gỡ annotation sẽ làm 15 khối {@code try/catch} lặng lẽ mất tác dụng mà mọi test khác vẫn xanh.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class AuditWriteRequiresNewIntegrationTest {

    @Container
    public static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    public static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private AuditLogService auditLogService;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private PlatformTransactionManager transactionManager;

    /**
     * Transaction của caller rollback ⇒ <b>dòng audit VẪN CÒN</b>.
     *
     * <p>Đây là bằng chứng trực tiếp nhất rằng lượt ghi đã commit ở một transaction khác. Không có
     * {@code REQUIRES_NEW}, dòng này sẽ biến mất cùng rollback và assertion cuối đỏ.
     */
    @Test
    void auditRowSurvivesARollbackOfTheCallersTransaction() {
        String targetId = "rollback-" + UUID.randomUUID();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> {
            // workspaceId = null có chủ ý: cột đó có FK sang "Workspace", nên một id bịa sẽ làm INSERT
            // hỏng vì lý do KHÁC với thứ test này đang đo. (Và việc nó hỏng NGAY tại lời gọi — chứ không
            // lúc commit — tự nó đã là một bằng chứng phụ rằng REQUIRES_NEW đang hoạt động.)
            // profileId thì không có FK, đúng như header V14 giải thích.
            auditLogService.record(null, "profile-x", null,
                    "payroll.payment_confirmed", "Payroll", targetId);
            // Nghiệp vụ hỏng SAU khi audit đã ghi — đúng kịch bản đánh đổi mô tả.
            throw new IllegalStateException("nghiệp vụ hỏng sau khi audit đã ghi");
        }));

        AuditLog row = findByTargetId(targetId);
        assertNotNull(row, "REQUIRES_NEW: dòng audit commit độc lập nên PHẢI sống sót qua rollback của "
                + "caller. Nếu assertion này đỏ, gần như chắc chắn ai đó vừa gỡ @Transactional"
                + "(REQUIRES_NEW) khỏi AuditLogServiceImpl.record — và 15 khối try/catch quanh nó vừa "
                + "lặng lẽ mất tác dụng.");
        assertEquals("payroll.payment_confirmed", row.getAction());
    }

    /**
     * Trong một transaction đang mở, dòng audit đọc được <b>NGAY</b>, không đợi caller commit.
     *
     * <p>Khẳng định vế còn lại của cùng một cơ chế: {@code REQUIRES_NEW} làm INSERT chạy và commit ngay
     * tại lời gọi. Đó chính là điều khiến {@code try/catch} của caller bắt được lỗi — nếu INSERT bị hoãn
     * tới lúc flush ({@code P7-15}), nó sẽ nổ ra ngoài mọi khối {@code catch}.
     */
    @Test
    void theAuditRowIsVisibleImmediatelyWhileTheCallerTransactionIsStillOpen() {
        String targetId = "immediate-" + UUID.randomUUID();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            auditLogService.record(null, "profile-y", null,
                    "crm.share_link_created", "ClientShareLink", targetId);

            assertNotNull(findByTargetId(targetId),
                    "dòng phải đọc được ngay trong khi transaction của caller còn đang mở");
        });

        assertNotNull(findByTargetId(targetId), "và vẫn còn sau khi caller commit");
    }

    private AuditLog findByTargetId(String targetId) {
        List<AuditLog> all = auditLogRepository.findAll();
        return all.stream().filter(r -> targetId.equals(r.getTargetId())).findFirst().orElse(null);
    }
}
