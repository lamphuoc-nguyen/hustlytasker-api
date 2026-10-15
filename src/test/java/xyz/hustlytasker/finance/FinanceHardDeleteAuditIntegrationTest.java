package xyz.hustlytasker.finance;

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
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.entity.Payment;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.repository.PaymentRepository;
import xyz.hustlytasker.finance.service.BillingProfileService;
import xyz.hustlytasker.finance.service.PaymentService;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/**
 * OC D4 (OPEN_ITEMS N19, Q-OC-15 = b) — hai chỗ xoá cứng của {@code finance} không để lại vết nào ngoài dòng audit, nhưng trước
 * D4 chúng chạy NGOÀI transaction: lệnh xoá đã commit trước khi tới lời gọi audit, nên "audit hỏng" chỉ được ghi log và hàng
 * vẫn mất không dấu vết. D4 kéo cả hai vào một {@code @Transactional} và để audit TRẦN (luật P7 F1, javadoc
 * {@code AuditLogService}): audit hỏng ⇒ ném ⇒ rollback ⇒ hàng còn nguyên. Test này chứng minh ROLLBACK THẬT trên Postgres
 * (unit test chỉ ghim "không nuốt lỗi"). {@code AuditLogService} được thay bằng mock để ép lỗi ở đúng bước đó.
 *
 * <p>Cron {@code workspace.hard_deleted} cố ý KHÔNG nằm trong D4 (Q-OC-15 = b): còn vết dự phòng {@code AUTH_AUDIT}, và bọc nó
 * đổi ngữ nghĩa từng-workspace-một-transaction của ba listener — dời sang §3B, kích hoạt khi Giai đoạn E đụng scheduler.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class FinanceHardDeleteAuditIntegrationTest {
    // This suite exercises payroll/finance with an explicitly authorized Supervisor (D6).
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;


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

    /** Mock để ép "audit down" đúng tại bước ghi audit; Mockito reset sau mỗi test nên các test "audit OK" không bị ảnh hưởng. */
    @MockitoBean
    private AuditLogService auditLogService;

    @Autowired private PaymentService paymentService;
    @Autowired private BillingProfileService billingProfileService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingProfileRepository billingProfileRepository;

    private record Fixture(User admin, Profile profile, Workspace workspace) {
    }

    /** admin = Profile ADMIN (deleteBillingProfile đòi) + Workspace ADMIN (cả hai đường đòi). Profile không có thuê bao ⇒ ghi được. */
    private Fixture fixture(String tag) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        User admin = userRepository.save(User.builder().username(tag + "_" + suffix).email(tag + "_" + suffix + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        Profile profile = profileRepository.save(Profile.builder().name("D4_" + tag + "_" + suffix).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name("D4WS_" + tag + "_" + suffix)
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build()));
        return new Fixture(admin, profile, workspace);
    }

    private Payment payment(Fixture f) {
        return paymentRepository.saveAndFlush(Payment.builder().clientId(1).workspaceId(f.workspace().getId()).profileId(f.profile().getId())
                .amount(BigDecimal.TEN).paidAt(LocalDateTime.now()).recordedById(f.admin().getId()).build());
    }

    private BillingProfile billingProfile(Fixture f) {
        return billingProfileRepository.saveAndFlush(BillingProfile.builder().profileName("Default").beneficiaryName("ABC").bankName("VCB")
                .accountNumber("123").profileId(f.profile().getId()).build());
    }

    private void auditDown() {
        doThrow(new RuntimeException("audit down")).when(auditLogService)
                .record(any(), any(), any(), any(), any(), any());
    }

    // ---- finance.payment_deleted --------------------------------------------------------------------------------------------

    @Test
    void deletePayment_auditDown_paymentRowSurvives() {
        Fixture f = fixture("d4_pay_down");
        Payment payment = payment(f);
        auditDown();

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> paymentService.deletePayment(f.admin().getId(), f.workspace().getId(), payment.getId()));
        assertEquals("audit down", ex.getMessage());

        assertTrue(paymentRepository.findById(payment.getId()).isPresent(),
                "audit hỏng ⇒ transaction rollback ⇒ Payment phải còn nguyên (trước D4: đã mất, chỉ có dòng log)");
    }

    @Test
    void deletePayment_auditOk_rowGoneAndAudited() {
        Fixture f = fixture("d4_pay_ok");
        Payment payment = payment(f);

        paymentService.deletePayment(f.admin().getId(), f.workspace().getId(), payment.getId());

        assertFalse(paymentRepository.findById(payment.getId()).isPresent());
        verify(auditLogService).record(eq(f.workspace().getId()), eq(f.profile().getId()), eq(f.admin().getId()),
                eq("finance.payment_deleted"), eq("Payment"), eq(payment.getId()));
    }

    // ---- finance.billing_profile_deleted ------------------------------------------------------------------------------------

    @Test
    void deleteBillingProfile_auditDown_billingProfileRowSurvives() {
        Fixture f = fixture("d4_bp_down");
        BillingProfile bp = billingProfile(f);
        auditDown();

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> billingProfileService.deleteBillingProfile(f.admin().getId(), f.workspace().getId(), bp.getId()));
        assertEquals("audit down", ex.getMessage());

        assertTrue(billingProfileRepository.findById(bp.getId()).isPresent(),
                "audit hỏng ⇒ transaction rollback ⇒ BillingProfile phải còn nguyên (trước D4: đã mất)");
    }

    @Test
    void deleteBillingProfile_auditOk_rowGoneAndAudited() {
        Fixture f = fixture("d4_bp_ok");
        BillingProfile bp = billingProfile(f);

        billingProfileService.deleteBillingProfile(f.admin().getId(), f.workspace().getId(), bp.getId());

        assertFalse(billingProfileRepository.findById(bp.getId()).isPresent());
        verify(auditLogService).record(isNull(), eq(f.profile().getId()), eq(f.admin().getId()),
                eq("finance.billing_profile_deleted"), eq("BillingProfile"), eq(bp.getId()));
    }
}
