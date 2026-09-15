package xyz.hustlytasker.portal.scheduler;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.portal.config.AuditRetentionProperties;
import xyz.hustlytasker.portal.config.AuditRetentionProperties.Mode;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.portal.scheduler.AuditLogRetentionJanitor.Report;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;

/**
 * BG4 / N18 — {@link AuditLogRetentionJanitor}: cửa sổ theo gói (Scale 365 · Studio 30), hai trục (profileId hoặc workspace của
 * profile), không đụng hàng hệ thống lẫn profile không gói, DRY_RUN mặc định (Q-BG-3 = (a)), sàn {@code min-days}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class AuditLogRetentionJanitorIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 15, 3, 40);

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
    @MockitoBean private Clock clock;

    @Autowired private AuditLogRetentionJanitor janitor;
    @Autowired private AuditRetentionProperties properties;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private PlanSubscriptionRepository subscriptionRepository;
    @Autowired private PlanSubscriptionMemberRepository subscriptionMemberRepository;

    @BeforeEach
    void setUp() {
        freezeAt(NOW);
    }

    @AfterEach
    void restoreDefaults() {
        properties.setMode(Mode.DRY_RUN);
        properties.setMinDays(30);
    }

    @Test
    void theDefaultModeIsDryRunAndItDeletesNothingWhileCountingWhatItWould() {
        assertEquals(Mode.DRY_RUN, properties.getMode(), "Q-BG-3 = (a): mặc định chỉ đếm");
        Tenant scale = tenant(PlanCode.SCALE);
        Long profileAxisOld = row(scale.profileId(), null, NOW.minusDays(400));
        Long workspaceAxisOld = row(null, scale.workspaceId(), NOW.minusDays(400));
        Long young = row(scale.profileId(), null, NOW.minusDays(100));

        Report report = janitor.sweep();

        assertEquals(Mode.DRY_RUN, report.mode());
        assertEquals(0, report.deleted());
        assertTrue(report.wouldDelete() >= 2, "phải đếm được ít nhất hai hàng quá 365 ngày của profile này");
        assertTrue(auditLogRepository.existsById(profileAxisOld));
        assertTrue(auditLogRepository.existsById(workspaceAxisOld));
        assertTrue(auditLogRepository.existsById(young));
    }

    @Test
    void executeDeletesOnlyExpiredRowsOfProfilesWithAPlanOnBothAxes() {
        Tenant scale = tenant(PlanCode.SCALE);
        Long scaleProfileAxisOld = row(scale.profileId(), null, NOW.minusDays(400));
        Long scaleWorkspaceAxisOld = row(null, scale.workspaceId(), NOW.minusDays(400));
        Long scaleYoung = row(scale.profileId(), null, NOW.minusDays(100));
        Tenant studio = tenant(PlanCode.STUDIO);
        Long studioOld = row(null, studio.workspaceId(), NOW.minusDays(40));
        Long studioYoung = row(studio.profileId(), null, NOW.minusDays(10));
        Tenant unplanned = tenant(null);
        Long unplannedOld = row(unplanned.profileId(), unplanned.workspaceId(), NOW.minusDays(400));
        Long systemOld = row(null, null, NOW.minusDays(400));

        properties.setMode(Mode.EXECUTE);
        Report report = janitor.sweep();

        assertEquals(Mode.EXECUTE, report.mode());
        assertTrue(report.deleted() >= 3);
        assertFalse(auditLogRepository.existsById(scaleProfileAxisOld), "trục profile, quá 365 ngày");
        assertFalse(auditLogRepository.existsById(scaleWorkspaceAxisOld), "trục workspace, quá 365 ngày");
        assertTrue(auditLogRepository.existsById(scaleYoung), "100 ngày < 365");
        assertFalse(auditLogRepository.existsById(studioOld), "Studio: 40 > 30");
        assertTrue(auditLogRepository.existsById(studioYoung), "Studio: 10 < 30");
        assertTrue(auditLogRepository.existsById(unplannedOld), "profile không gói: không có luật ⇒ không đụng");
        assertTrue(auditLogRepository.existsById(systemOld), "hàng hệ thống (cả hai null): không đụng");
    }

    @Test
    void theFloorKeepsRowsYoungerThanMinDaysEvenWhenThePlanWindowIsShorter() {
        Tenant scale = tenant(PlanCode.SCALE);
        Long old = row(scale.profileId(), null, NOW.minusDays(400));

        properties.setMinDays(500);
        properties.setMode(Mode.EXECUTE);
        janitor.sweep();

        assertTrue(auditLogRepository.existsById(old), "sàn 500 > 365 của gói ⇒ 400 ngày vẫn trong cửa sổ");
    }

    @Test
    void theScheduledEntryPointRunsTheSameSweep() {
        Tenant scale = tenant(PlanCode.SCALE);
        Long old = row(scale.profileId(), null, NOW.minusDays(400));

        properties.setMode(Mode.EXECUTE);
        janitor.purgeExpiredAuditLogs();

        assertFalse(auditLogRepository.existsById(old));
    }

    // ---- fixtures -----------------------------------------------------------------------------------------

    private record Tenant(String profileId, String workspaceId) {
    }

    /** Mỗi test một profile + workspace riêng (container dùng chung, không reset DB); {@code plan == null} = không gói. */
    private Tenant tenant(PlanCode plan) {
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(false).build());
        if (plan != null) {
            PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                    .ownerProfileId(profile.getId()).planCode(plan).status(SubscriptionStatus.ACTIVE)
                    .billingInterval(BillingInterval.MONTH)
                    .currentPeriodStart(NOW.minusDays(10)).currentPeriodEnd(NOW.plusDays(20)).build());
            subscriptionMemberRepository.save(PlanSubscriptionMember.builder()
                    .subscriptionId(s.getId()).profileId(profile.getId()).addedAt(NOW).build());
        }
        return new Tenant(profile.getId(), workspace.getId());
    }

    private Long row(String profileId, String workspaceId, LocalDateTime createdAt) {
        return auditLogRepository.save(AuditLog.builder()
                .profileId(profileId).workspaceId(workspaceId)
                .action("bg4.retention.test").targetType("Workspace").targetId(workspaceId)
                .createdAt(createdAt).build()).getId();
    }

    private void freezeAt(LocalDateTime utcMoment) {
        Instant instant = utcMoment.toInstant(ZoneOffset.UTC);
        org.mockito.Mockito.doReturn(instant).when(clock).instant();
        org.mockito.Mockito.doReturn(ZoneId.of("UTC")).when(clock).getZone();
        org.mockito.Mockito.doAnswer(inv -> Clock.fixed(instant, inv.getArgument(0)))
                .when(clock).withZone(any());
    }
}
