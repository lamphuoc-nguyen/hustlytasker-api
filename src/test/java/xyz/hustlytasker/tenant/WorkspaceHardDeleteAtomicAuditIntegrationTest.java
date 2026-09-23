package xyz.hustlytasker.tenant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * OC E1c (N19 phần cron, §3B kích hoạt bởi E1b; chọn (a) 2026-09-23) — <b>xoá cứng workspace và dòng audit của nó đi cùng
 * nhau: không có audit thì không xoá, xoá hỏng thì không có audit.</b>
 *
 * <p>Trước lượt này: audit ghi TRƯỚC lệnh xoá, bọc try/catch, ngoài mọi transaction ⇒ audit hỏng thì workspace vẫn mất (vết chỉ
 * còn dòng SLF4J {@code AUTH_AUDIT}), còn xoá hỏng (FK RESTRICT) thì bảng {@code AuditLog} vẫn ghi "đã xoá cứng" một workspace còn
 * sống. Nay: event dọn dẹp vẫn phát NGOÀI transaction như cũ (listener giữ ngữ nghĩa dọn từng phần — task có {@code Rating}
 * không chặn cả workspace), rồi {@code WorkspaceHardDeleteWorker} làm delete → flush → audit trong MỘT transaction REQUIRES_NEW.
 *
 * <p>Cùng khuôn {@code FinanceHardDeleteAuditIntegrationTest} (D4): {@code AuditLogService} là mock để ép "audit down" đúng chỗ.
 * Bẫy treo (audit REQUIRES_NEW mang {@code workspaceId} thật chờ khoá hàng của transaction đang xoá) chỉ tái hiện được với audit
 * THẬT — ghim ở {@code WorkspaceHardDeleteAuditIntegrationTest} (timeout thread riêng).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class WorkspaceHardDeleteAtomicAuditIntegrationTest {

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

    @MockitoBean
    private AuditLogService auditLogService;

    @Autowired private WorkspaceService workspaceService;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void anAuditFailureKeepsTheWorkspace() {
        Workspace doomed = newExpiredWorkspace();
        doThrow(new RuntimeException("audit down")).when(auditLogService).record(any(), any(), any(), any(), any(), any());

        workspaceService.hardDeleteExpiredWorkspaces();

        assertTrue(workspaceRepository.existsById(doomed.getId()),
                "audit hỏng ⇒ rollback: thao tác không hoàn tác được này không được xảy ra mà không có vết trong bảng AuditLog");
    }

    @Test
    void oneWorkspacesAuditFailureDoesNotStopTheRestOfTheSweep() {
        Workspace unlucky = newExpiredWorkspace();
        Workspace fine = newExpiredWorkspace();
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(any(), any(), any(), eq("workspace.hard_deleted"), eq("Workspace"), eq(unlucky.getId()));

        workspaceService.hardDeleteExpiredWorkspaces();

        assertTrue(workspaceRepository.existsById(unlucky.getId()), "workspace có audit hỏng phải còn, đêm sau thử lại");
        assertFalse(workspaceRepository.existsById(fine.getId()), "một workspace hỏng không được kéo cả lượt quét");
    }

    @Test
    void theAuditRowIsRecordedWithoutWorkspaceIdAndWithTheProfile() {
        Workspace doomed = newExpiredWorkspace();

        workspaceService.hardDeleteExpiredWorkspaces();

        assertFalse(workspaceRepository.existsById(doomed.getId()));
        // workspaceId = null: trạng thái cuối vốn đã là null (V12 SET NULL); ghi giá trị thật trong transaction đang xoá thì câu
        // INSERT (REQUIRES_NEW) chờ khoá hàng Workspace của chính transaction đó ⇒ treo. targetId + profileId vẫn mô tả đủ.
        verify(auditLogService).record(isNull(), eq(doomed.getProfileId()), isNull(),
                eq("workspace.hard_deleted"), eq("Workspace"), eq(doomed.getId()));
    }

    @Test
    void aDeleteBlockedByARestrictChildLeavesNoHardDeleteAuditRow() {
        Workspace blocked = newExpiredWorkspace();
        // PerformanceMetric_workspaceId_fkey là ON DELETE RESTRICT và không listener nào dọn bảng này (chưa có entity JPA).
        User user = userRepository.save(User.builder().username("e1c_" + UUID.randomUUID().toString().substring(0, 8))
                .email(UUID.randomUUID() + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        String metricId = "pm-" + UUID.randomUUID();
        jdbc.update("INSERT INTO \"PerformanceMetric\" (id, \"userId\", month, year, \"workspaceId\") VALUES (?, ?, 1, 2026, ?)",
                metricId, user.getId(), blocked.getId());
        try {
            workspaceService.hardDeleteExpiredWorkspaces();

            assertTrue(workspaceRepository.existsById(blocked.getId()), "FK RESTRICT ⇒ xoá hỏng, workspace còn");
            verify(auditLogService, never()).record(any(), any(), any(), eq("workspace.hard_deleted"), eq("Workspace"), eq(blocked.getId()));
        } finally {
            jdbc.update("DELETE FROM \"PerformanceMetric\" WHERE id = ?", metricId);
        }
    }

    private Workspace newExpiredWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("E1c_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .hardDeleteAfter(LocalDateTime.now().minusDays(1))
                .marketplaceOpen(false).build());
    }
}
