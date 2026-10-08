package xyz.hustlytasker.common.scheduling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.billing.scheduler.BillingJanitor;
import xyz.hustlytasker.notification.scheduler.NotificationDigestScheduler;
import xyz.hustlytasker.portal.scheduler.AuditLogRetentionJanitor;
import xyz.hustlytasker.review.scheduler.CommentAttachmentJanitor;
import xyz.hustlytasker.review.scheduler.ReviewTrashPurgeJanitor;
import xyz.hustlytasker.review.scheduler.ReviewUploadJanitor;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.scheduler.WorkspaceHardDeleteScheduler;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

/**
 * OC E1b (Q-OC-17 = a, H2) — <b>mỗi entry {@code @Scheduled} được khoá phải bỏ lượt khi một instance khác đang giữ khoá của nó.</b>
 *
 * <p>"Instance khác" = một kết nối JDBC riêng cầm đúng khoá của job. Entry được gọi thẳng như scheduler gọi; kết quả của
 * {@link ScheduledJobLock#runExclusive} cho đúng tên khoá được ghi lại qua spy (gọi phương thức thật, chỉ chép kết quả):
 * lượt đầu (khoá bị giữ) phải là {@code false}, lượt sau khi nhả phải là {@code true}. Entry chưa gắn khoá thì không có lượt
 * nào được ghi ⇒ đỏ. Việc "bỏ lượt thì thân job không chạy" đã ghim ở {@link ScheduledJobLockIntegrationTest}; test dữ liệu
 * thật cho đúng kịch bản H2 (hai instance cùng quét 03:00) ở {@link #anExpiredWorkspaceSurvivesWhileAnotherInstanceHoldsTheHardDeleteLock}.
 *
 * <p>Chỉ ghi lượt gọi từ CHÍNH thread test: cron thật vẫn chạy trong context test (vd {@code reconcileStuckProcessingVersions}
 * mỗi 10 phút) và không được lẫn vào kết quả.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class ScheduledJobLockWiringIntegrationTest {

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

    @MockitoSpyBean
    private ScheduledJobLock jobLock;

    @Autowired private ReviewTrashPurgeJanitor trashPurgeJanitor;
    @Autowired private AuditLogRetentionJanitor auditLogRetentionJanitor;
    @Autowired private BillingJanitor billingJanitor;
    @Autowired private CommentAttachmentJanitor commentAttachmentJanitor;
    @Autowired private ReviewUploadJanitor reviewUploadJanitor;
    @Autowired private WorkspaceHardDeleteScheduler hardDeleteScheduler;
    @Autowired private NotificationDigestScheduler digestScheduler;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private ProfileRepository profileRepository;

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            ReviewTrashPurgeJanitor.LOCK_PURGE,
            AuditLogRetentionJanitor.LOCK_RETENTION,
            BillingJanitor.LOCK_HOURLY,
            CommentAttachmentJanitor.LOCK_ORPHANS,
            ReviewUploadJanitor.LOCK_EXPIRE_INFLIGHT,
            ReviewUploadJanitor.LOCK_STUCK_UPLOADED,
            ReviewUploadJanitor.LOCK_STUCK_PROCESSING,
            ReviewUploadJanitor.LOCK_REENQUEUE_WEBHOOKS,
            ReviewUploadJanitor.LOCK_TRASH_EXPIRED_FAILED,
            WorkspaceHardDeleteScheduler.LOCK_HARD_DELETE,
            NotificationDigestScheduler.LOCK_DIGEST
    })
    void anotherInstanceHoldingTheJobLockMakesThisInstanceSkipTheRun(String lockName) throws Exception {
        List<Boolean> outcomes = recordOutcomesOf(lockName);

        try (Connection otherInstance = rawConnection()) {
            advisory(otherInstance, "pg_advisory_lock", lockName);
            entry(lockName).run();
            advisory(otherInstance, "pg_advisory_unlock", lockName);
        }
        entry(lockName).run();

        assertEquals(List.of(false, true), outcomes,
                "lượt 1: instance khác giữ khoá ⇒ bỏ lượt; lượt 2: đã nhả ⇒ chạy. Rỗng = entry chưa gắn ScheduledJobLock");
    }

    /** H2 nguyên văn: hai instance cùng quét lúc 03:00 — instance thua không được xoá gì. */
    @Test
    void anExpiredWorkspaceSurvivesWhileAnotherInstanceHoldsTheHardDeleteLock() throws Exception {
        Workspace doomed = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID())
                .profileId(profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build()).getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .hardDeleteAfter(LocalDateTime.now().minusDays(1))
                .marketplaceOpen(false).build());

        try (Connection otherInstance = rawConnection()) {
            advisory(otherInstance, "pg_advisory_lock", WorkspaceHardDeleteScheduler.LOCK_HARD_DELETE);
            hardDeleteScheduler.hardDeleteExpiredWorkspaces();
            assertTrue(workspaceRepository.existsById(doomed.getId()), "instance thua khoá không được xoá workspace nào");
            advisory(otherInstance, "pg_advisory_unlock", WorkspaceHardDeleteScheduler.LOCK_HARD_DELETE);
        }

        hardDeleteScheduler.hardDeleteExpiredWorkspaces();
        assertFalse(workspaceRepository.existsById(doomed.getId()), "khoá đã nhả ⇒ lượt kế tiếp xoá như thường");
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private Runnable entry(String lockName) {
        return switch (lockName) {
            case ReviewTrashPurgeJanitor.LOCK_PURGE -> trashPurgeJanitor::purgeExpiredTrash;
            case AuditLogRetentionJanitor.LOCK_RETENTION -> auditLogRetentionJanitor::purgeExpiredAuditLogs;
            case BillingJanitor.LOCK_HOURLY -> billingJanitor::hourly;
            case CommentAttachmentJanitor.LOCK_ORPHANS -> commentAttachmentJanitor::sweepOrphans;
            case ReviewUploadJanitor.LOCK_EXPIRE_INFLIGHT -> reviewUploadJanitor::expireInflightUploads;
            case ReviewUploadJanitor.LOCK_STUCK_UPLOADED -> reviewUploadJanitor::reconcileStuckUploadedVersions;
            case ReviewUploadJanitor.LOCK_STUCK_PROCESSING -> reviewUploadJanitor::reconcileStuckProcessingVersions;
            case ReviewUploadJanitor.LOCK_REENQUEUE_WEBHOOKS -> reviewUploadJanitor::reenqueueUnprocessedWebhooks;
            case ReviewUploadJanitor.LOCK_TRASH_EXPIRED_FAILED -> reviewUploadJanitor::trashExpiredFailedVersions;
            case WorkspaceHardDeleteScheduler.LOCK_HARD_DELETE -> hardDeleteScheduler::hardDeleteExpiredWorkspaces;
            case NotificationDigestScheduler.LOCK_DIGEST -> digestScheduler::sendDigestEmails;
            default -> throw new IllegalArgumentException(lockName);
        };
    }

    private List<Boolean> recordOutcomesOf(String lockName) {
        Thread testThread = Thread.currentThread();
        List<Boolean> outcomes = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            boolean ran = (boolean) invocation.callRealMethod();
            if (Thread.currentThread() == testThread && lockName.equals(invocation.getArgument(0))) {
                outcomes.add(ran);
            }
            return ran;
        }).when(jobLock).runExclusive(anyString(), any(Runnable.class));
        return outcomes;
    }

    private static Connection rawConnection() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static void advisory(Connection c, String function, String jobName) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + function + "(?, hashtext(?))")) {
            ps.setInt(1, ScheduledJobLock.LOCK_CLASS_ID);
            ps.setString(2, jobName);
            ps.execute();
        }
    }
}
