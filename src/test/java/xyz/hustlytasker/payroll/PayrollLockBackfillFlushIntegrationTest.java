package xyz.hustlytasker.payroll;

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
import xyz.hustlytasker.payroll.entity.PayrollLock;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OC D8 (OPEN_ITEMS N22, OC-33) — soát 58 method {@code @Modifying(clearAutomatically = true)} không có
 * {@code flushAutomatically} theo câu hỏi của N22: <i>"có caller nào SỬA entity rồi gọi nó trong CÙNG transaction không?"</i>.
 * Chỗ duy nhất tìm thấy: {@code PayrollBonusServiceImpl.calculate} đặt {@code isLocked/lockedBy/lockedAt} lên {@code PayrollLock},
 * {@code save()} (chưa flush) rồi gọi {@code MonthlyRankRepository.backfillPayrollLockId} — câu UPDATE hàng loạt trên bảng KHÁC.
 * Hôm nay nó sống sót chỉ vì cùng transaction còn các INSERT {@code MonthlyRank} đang chờ, và Hibernate auto-flush toàn bộ khi
 * bảng của câu UPDATE trùng với bảng có thay đổi chờ — một tình cờ, không phải hợp đồng.
 *
 * <p>Test tái hiện đúng hình dạng N22 mà KHÔNG có INSERT {@code MonthlyRank} nào che: sửa một {@code PayrollLock} đang được quản
 * lý, {@code save()}, rồi gọi {@code backfillPayrollLockId} trong cùng transaction. Trước vá: {@code clear()} vứt thay đổi chưa
 * flush, commit xong hàng vẫn mang giá trị cũ, không exception, không log. Sau vá ({@code flushAutomatically = true}): UPDATE của
 * entity chạy trước câu bulk.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class PayrollLockBackfillFlushIntegrationTest {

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

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private PayrollLockRepository payrollLockRepository;
    @Autowired private MonthlyRankRepository monthlyRankRepository;

    @Test
    void aManagedLockEditedBeforeTheBackfillSurvivesTheClear() {
        Profile profile = profileRepository.save(Profile.builder().name("D8_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("D8WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(9).cycleYear(2026).build());
        PayrollLock lock = payrollLockRepository.save(PayrollLock.builder().month(9).year(2026).workspaceId(ws.getId())
                .profileId(profile.getId()).isLocked(false).lockedBy("first").lockedAt(LocalDateTime.now()).build());

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            PayrollLock managed = payrollLockRepository.findById(lock.getId()).orElseThrow();
            managed.setIsLocked(true);
            managed.setLockedBy("second");
            payrollLockRepository.save(managed); // save() = chờ flush, đúng như calculate
            // Không có dòng MonthlyRank nào của cycle này ⇒ 0 hàng; điều quan trọng là clear() sau câu này.
            assertEquals(0, monthlyRankRepository.backfillPayrollLockId(ws.getId(), 9, 2026, managed.getId()));
        });

        PayrollLock after = payrollLockRepository.findById(lock.getId()).orElseThrow();
        assertTrue(Boolean.TRUE.equals(after.getIsLocked()), "isLocked=true đặt trước câu bulk phải được ghi xuống");
        assertEquals("second", after.getLockedBy(), "lockedBy đặt trước câu bulk bị clear() vứt im lặng khi thiếu flushAutomatically");
    }
}
