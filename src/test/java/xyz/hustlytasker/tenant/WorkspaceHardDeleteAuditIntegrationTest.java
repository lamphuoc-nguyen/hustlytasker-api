package xyz.hustlytasker.tenant;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.scheduler.WorkspaceHardDeleteScheduler;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F16 D7 + G6 — <b>dòng audit phải sống sót qua chính thao tác xoá mà nó ghi lại.</b>
 *
 * <h2>Cái bẫy test này tồn tại để đóng lại vĩnh viễn</h2>
 * {@code AuditLog_workspaceId_fkey} là {@code ON DELETE CASCADE} trong baseline ({@code V1:3726}), và
 * sequence msg#25 vẽ đúng thứ tự "audit … <b>rồi</b> workspace.delete cascade". Làm theo nghĩa đen thì
 * dòng audit vừa ghi bị chính câu lệnh kế tiếp xoá — <b>im lặng, không lỗi nào được ném</b>, và cách duy
 * nhất phát hiện là đi tìm một dòng mà không ai biết là nó từng tồn tại. Code trước F16 thoát bẫy này
 * hoàn toàn do tình cờ: nó ghi SLF4J chứ chưa ghi bảng, còn D7 thì thêm đúng cái ghi bảng đó.
 *
 * <p>{@code V12__auditlog_workspaceid_set_null.sql} đổi FK sang {@code ON DELETE SET NULL}. Test này ghim
 * kết quả: dòng ở lại, {@code workspaceId} thành NULL, còn {@code action}/{@code targetType}/
 * {@code targetId} vẫn tự mô tả đủ chuyện gì đã xảy ra.
 *
 * <h2>Vì sao có một test cho dòng audit của module KHÁC</h2>
 * Vì đó mới là toàn bộ giá trị của G6. Lỗi CASCADE này không do F16 tạo ra — nó đã ở đó từ hệ Next.js
 * cũ, và <b>8 call site đã ship</b> của {@code payroll}/{@code finance}/{@code crm} đang ghi vào đúng
 * bảng ấy. Nếu chỉ test dòng của F16 thì ta chứng minh được migration cứu được thứ mình vừa viết, mà
 * không chứng minh được nó cứu lịch sử tiền lương và thanh toán — thứ đắt hơn nhiều.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
// OC E1c: audit THẬT ⇒ đây là nơi bẫy treo tái hiện được (audit REQUIRES_NEW mang workspaceId thật chờ khoá hàng của chính
// transaction đang xoá). Thread riêng: lệnh JDBC đang chờ khoá không nhận interrupt, timeout cùng thread sẽ không bao giờ nổ.
@Timeout(value = 60, unit = java.util.concurrent.TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class WorkspaceHardDeleteAuditIntegrationTest {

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

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private WorkspaceHardDeleteScheduler scheduler;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private AuditLogService auditLogService;
    @Autowired private EntityManager em;

    /**
     * Nửa "F16 tự ghi": cron ghi dòng audit của chính nó rồi xoá workspace, và dòng ấy phải còn.
     */
    @Test
    void theHardDeleteAuditRowOutlivesTheWorkspaceItRecords() {
        Workspace doomed = newExpiredWorkspace();
        String workspaceId = doomed.getId();

        scheduler.hardDeleteExpiredWorkspaces();
        em.clear();

        assertFalse(workspaceRepository.findById(workspaceId).isPresent(), "workspace phải bị xoá cứng");

        AuditLog row = findAuditRow("workspace.hard_deleted", workspaceId);
        assertNotNull(row, "dòng audit của một thao tác KHÔNG HOÀN TÁC ĐƯỢC phải sống sót qua nó");
        assertNull(row.getWorkspaceId(),
                "SET NULL: cột trỏ tới workspace đã mất phải rỗng — đó là cái giá của việc dòng còn sống");
        assertEquals(workspaceId, row.getTargetId(),
                "targetId vẫn phải nói ra workspace NÀO đã bị xoá — nếu không thì dòng sống sót cũng vô nghĩa");
        assertEquals("Workspace", row.getTargetType());
        assertNull(row.getActorUserId(), "cron không có người thực hiện — annotation `SYSTEM khi cron` của diagram");
    }

    /**
     * Nửa quan trọng hơn: một dòng audit <b>có sẵn từ trước</b>, do một module khác ghi
     * ({@code payroll}/{@code finance}/{@code crm} — 8 call site đã ship), cũng phải sống sót.
     *
     * <p>Đây mới là thứ G6 thật sự cứu. Trước {@code V12}, hard-delete một workspace sẽ xoá sạch mọi vết
     * {@code payroll.payment_confirmed} / {@code finance.payment_recorded} của nó — lịch sử của những
     * thao tác tiền bạc không hoàn tác được, biến mất cùng lúc với thứ chúng ghi lại.
     */
    @Test
    void aPreExistingAuditRowFromAnotherModuleAlsoSurvivesTheCascade() {
        Workspace doomed = newExpiredWorkspace();
        String workspaceId = doomed.getId();
        String profileId = doomed.getProfileId();
        String payrollTargetId = "payroll-" + UUID.randomUUID();
        auditLogService.record(workspaceId, profileId, null, "payroll.payment_confirmed", "Payroll", payrollTargetId);
        em.clear();
        assertNotNull(findAuditRow("payroll.payment_confirmed", payrollTargetId), "thiết lập test hỏng");

        scheduler.hardDeleteExpiredWorkspaces();
        em.clear();

        AuditLog row = findAuditRow("payroll.payment_confirmed", payrollTargetId);
        assertNotNull(row, "vết audit của payroll KHÔNG được biến mất cùng workspace — đây là toàn bộ mục đích của G6");
        assertNull(row.getWorkspaceId());
        assertEquals(payrollTargetId, row.getTargetId(), "vẫn đọc ra được nó nói về khoản chi nào");
        // P7 D13 — profileId đứng NGOÀI cascade của V12, nên dòng sống sót giữ được nhiều ngữ cảnh
        // hơn trước: mất workspace nhưng vẫn biết thuộc profile nào, tức vẫn đọc được qua đường
        // profile-scoped mà P7 sắp dựng. Không phải tình cờ — xem V14 và checklist P7 §4A D13.
        assertEquals(profileId, row.getProfileId(),
                "profileId phải sống sót — nó là thứ DUY NHẤT còn nói được vết audit này thuộc về ai");
    }

    /**
     * Ca đối chứng: khi workspace CÒN SỐNG, {@code workspaceId} vẫn phải được điền.
     *
     * <p>Không có test này thì {@link #theHardDeleteAuditRowOutlivesTheWorkspaceItRecords()} xanh kể cả
     * khi ai đó "sửa" bằng cách đơn giản là không bao giờ ghi {@code workspaceId} nữa — một cách làm cho
     * cascade không với tới bằng việc vứt bỏ chính thông tin cần giữ. G6 giữ cột có giá trị lúc bình
     * thường và chỉ nhả nó ra khi buộc phải nhả.
     */
    @Test
    void anAuditRowKeepsItsWorkspaceIdWhileTheWorkspaceIsStillAlive() {
        Workspace alive = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(newProfile().getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(false).build());
        String targetId = "invoice-" + UUID.randomUUID();

        auditLogService.record(alive.getId(), alive.getProfileId(), null, "finance.payment_recorded", "Payment", targetId);
        em.clear();

        AuditLog row = findAuditRow("finance.payment_recorded", targetId);
        assertNotNull(row);
        assertEquals(alive.getId(), row.getWorkspaceId(),
                "lúc bình thường cột này PHẢI có giá trị — G6 không phải là 'thôi đừng ghi nữa'");
        assertEquals(alive.getProfileId(), row.getProfileId(),
                "P7 D11 — trục tenant thứ hai cũng phải được điền lúc bình thường, cùng lý do trên");
    }

    /**
     * Cron chạy hai lần: lần hai không còn workspace nào để xoá, và <b>không đẻ thêm dòng audit</b>.
     *
     * <p>Một sweep audit-rồi-xoá mà không idempotent sẽ làm bẩn chính lịch sử nó đang giữ. Đây cũng là
     * ca duy nhất trong F16 mà D2 ("idempotent nên không cần lock") áp lên một sweep có GHI, không phải
     * một sweep chỉ xoá theo tuổi.
     */
    @Test
    void runningTheHardDeleteSweepTwiceDoesNotDuplicateTheAuditRow() {
        Workspace doomed = newExpiredWorkspace();
        String workspaceId = doomed.getId();

        scheduler.hardDeleteExpiredWorkspaces();
        scheduler.hardDeleteExpiredWorkspaces();
        em.clear();

        List<AuditLog> rows = auditLogRepository.findAll().stream()
                .filter(r -> "workspace.hard_deleted".equals(r.getAction()))
                .filter(r -> workspaceId.equals(r.getTargetId()))
                .toList();
        assertEquals(1, rows.size(), "lượt hai không còn gì để xoá nên cũng không được ghi thêm vết");
        assertTrue(workspaceRepository.findById(workspaceId).isEmpty());
    }

    // ---- hạ tầng test ----------------------------------------------------------------------------

    private Profile newProfile() {
        return profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
    }

    /** Một workspace đã hết cửa sổ khôi phục 30 ngày — đúng tập mà cron 03:00 quét. */
    private Workspace newExpiredWorkspace() {
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(newProfile().getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .hardDeleteAfter(LocalDateTime.now().minusDays(1))
                .marketplaceOpen(false).build());
    }

    /**
     * Tìm theo {@code action} + {@code targetId} chứ KHÔNG qua
     * {@code findByWorkspaceIdAndTargetTypeAndTargetIdOrderByCreatedAtAsc}: câu đó lọc theo
     * {@code workspaceId}, mà cột ấy chính là thứ vừa bị SET NULL. Dùng nó ở đây sẽ không tìm thấy gì
     * và test sẽ báo "dòng đã mất" trong khi dòng vẫn còn nguyên — một kết luận sai từ một truy vấn sai.
     */
    private AuditLog findAuditRow(String action, String targetId) {
        return auditLogRepository.findAll().stream()
                .filter(r -> action.equals(r.getAction()) && targetId.equals(r.getTargetId()))
                .findFirst()
                .orElse(null);
    }
}
