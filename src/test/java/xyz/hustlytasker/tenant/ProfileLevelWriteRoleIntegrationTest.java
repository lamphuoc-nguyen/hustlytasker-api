package xyz.hustlytasker.tenant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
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
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.dto.request.MoveClientRequest;
import xyz.hustlytasker.crm.dto.request.RenameClientRequest;
import xyz.hustlytasker.crm.dto.request.SetClientAcceptsRequestsRequest;
import xyz.hustlytasker.crm.dto.request.SetClientBriefRequest;
import xyz.hustlytasker.crm.dto.request.BrandFolderRequest;
import xyz.hustlytasker.crm.dto.request.SetBrandFolderRequest;
import xyz.hustlytasker.crm.service.ClientService;
import xyz.hustlytasker.finance.dto.request.BillingProfileRequest;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.service.BillingProfileService;
import xyz.hustlytasker.payroll.dto.request.RecordPayrollPaymentRequest;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.service.PayrollBonusService;
import xyz.hustlytasker.payroll.service.PayrollPaymentService;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AF Giai đoạn B (OPEN_ITEMS N46, phương án (a) chốt 2026-09-12): hồ sơ thanh toán (số tài khoản in lên MỌI hoá đơn của profile),
 * client CRM và bảng lương là dữ liệu của CẢ profile, nên chỉ Profile ADMIN được ghi. Người bị chặn là Workspace ADMIN không có
 * {@code ProfileRole.ADMIN} — đúng hình dạng sinh ra khi {@code changeMemberRole} nâng một MEMBER lên ADMIN (không đổi ProfileRole).
 *
 * <p>ĐỌC giữ nguyên Workspace ADMIN: người lập hoá đơn phải chọn được hồ sơ thanh toán và client.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class ProfileLevelWriteRoleIntegrationTest {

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

    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private BillingProfileService billingProfileService;
    @Autowired private BillingProfileRepository billingProfileRepository;
    @Autowired private ClientService clientService;
    @Autowired private ClientRepository clientRepository;
    @Autowired private PayrollPaymentService payrollPaymentService;
    @Autowired private PayrollPeriodRepository payrollPeriodRepository;
    @Autowired private PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Autowired private PayrollBonusService payrollBonusService;
    @Autowired private PayrollRepository payrollRepository;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;

    @Test
    void aWorkspaceAdminWhoIsNotProfileAdminIsDeniedOnEveryProfileLevelWriteAndLeavesNothingBehind() {
        Fixture f = fixture("n46");
        String o = f.owner().getId();
        String a = f.workspaceAdmin().getId();
        String ws = f.workspace().getId();

        // Dữ liệu có sẵn do chủ profile tạo — các ô sửa/xoá cần thứ để nhắm vào.
        String billingProfileId = billingProfileService.createBillingProfile(o, ws, billingRequest("Owner account")).getId();
        Integer root = clientService.createClient(o, ws, clientRequest("Root", null)).getId();
        Integer child = clientService.createClient(o, ws, clientRequest("Child", root)).getId();
        Integer other = clientService.createClient(o, ws, clientRequest("Other", null)).getId();
        Integer trashed = clientService.createClient(o, ws, clientRequest("Trashed", null)).getId();
        clientService.deleteClient(o, ws, trashed);
        // Payroll period round A: payments are recorded against a LOCKED period's snapshot.
        String period = lockedPeriodPaying(f, f.owner(), f.workspaceAdmin()).getId();
        payrollPaymentService.recordPayment(o, ws, period, payment(o));

        List<String> leaks = new ArrayList<>();
        denied(leaks, "finance.createBillingProfile", () -> billingProfileService.createBillingProfile(a, ws, billingRequest("Admin account")));
        denied(leaks, "finance.updateBillingProfile", () -> billingProfileService.updateBillingProfile(a, ws, billingProfileId, billingRequest("Admin account")));
        denied(leaks, "finance.deleteBillingProfile", () -> billingProfileService.deleteBillingProfile(a, ws, billingProfileId));
        denied(leaks, "crm.createClient", () -> clientService.createClient(a, ws, clientRequest("Admin client", null)));
        denied(leaks, "crm.renameClient", () -> clientService.renameClient(a, ws, other, RenameClientRequest.builder().name("Renamed").build()));
        denied(leaks, "crm.setAcceptsRequests", () -> clientService.setAcceptsRequests(a, ws, other,
                SetClientAcceptsRequestsRequest.builder().acceptsRequests(true).build()));
        denied(leaks, "crm.setBrandFolder", () -> clientService.setBrandFolder(a, ws, other,
                SetBrandFolderRequest.builder().brandFolderId(null).build()));
        // V57 — the three folder writes are profile-admin too: a heading is agency-wide furniture.
        denied(leaks, "crm.createBrandFolder", () -> clientService.createBrandFolder(a, ws,
                BrandFolderRequest.builder().name("Retainer clients").build()));
        denied(leaks, "crm.renameBrandFolder", () -> clientService.renameBrandFolder(a, ws, "nope",
                BrandFolderRequest.builder().name("Renamed").build()));
        denied(leaks, "crm.deleteBrandFolder", () -> clientService.deleteBrandFolder(a, ws, "nope"));
        // D1 now checks the workspace's explicit Brief permission, independently of Profile admin status.
        AppException briefDenied = assertThrows(AppException.class, () -> clientService.setBrief(a, ws, other,
                SetClientBriefRequest.builder().brief("<p>x</p>").baseRevision(0L).build()));
        assertEquals(ErrorCode.WORKSPACE_ACCESS_DENIED, briefDenied.getErrorCode());
        denied(leaks, "crm.reorderClients", () -> clientService.reorderClients(a, ws, List.of(other, root)));
        denied(leaks, "crm.swapWithParent", () -> clientService.swapWithParent(a, ws, child));
        denied(leaks, "crm.moveClient", () -> clientService.moveClient(a, ws, other, MoveClientRequest.builder().parentId(root).build()));
        denied(leaks, "crm.deleteClient", () -> clientService.deleteClient(a, ws, other));
        denied(leaks, "crm.restoreClient", () -> clientService.restoreClient(a, ws, trashed));
        denied(leaks, "crm.permanentlyDeleteClient", () -> clientService.permanentlyDeleteClient(a, ws, trashed));
        denied(leaks, "payroll.recordPayment", () -> payrollPaymentService.recordPayment(a, ws, period, payment(a)));
        denied(leaks, "payroll.revertPayment", () -> payrollPaymentService.revertPayment(a, ws, period, o, "not mine to undo"));
        denied(leaks, "payroll.calculateBonus", () -> payrollBonusService.lock(a, ws, period));
        denied(leaks, "payroll.revertBonus", () -> payrollBonusService.unlock(a, ws, period));
        assertTrue(leaks.isEmpty(), "Workspace ADMIN ghi được dữ liệu cấp profile ở: " + leaks);

        List<BillingProfile> billingProfiles = billingProfileRepository.findByProfileId(f.profile().getId());
        assertEquals(1, billingProfiles.size());
        assertEquals("Owner account", billingProfiles.get(0).getProfileName());
        Client otherAfter = clientRepository.findById(other).orElseThrow();
        assertEquals("Other", otherAfter.getName());
        assertEquals(null, otherAfter.getParentId());
        assertEquals("ACTIVE", otherAfter.getStatus());
        assertEquals(root, clientRepository.findById(child).orElseThrow().getParentId());
        assertEquals("SOFT_DELETED", clientRepository.findById(trashed).orElseThrow().getStatus());
        assertTrue(clientRepository.findByProfileIdAndParentIdIsNullAndStatus(f.profile().getId(), "ACTIVE").stream()
                .noneMatch(c -> "Admin client".equals(c.getName())));
        assertTrue(payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(period, o, Payroll.STATUS_PAID).isPresent(),
                "dòng lương chủ profile đã xác nhận phải còn nguyên (không bị Workspace ADMIN hoàn tác)");
        assertTrue(payrollRepository.findByWorkspaceIdAndPayrollPeriodIdAndUserIdOrderByCreatedAtDesc(ws, period, a).isEmpty(),
                "Workspace ADMIN không được tự đánh dấu lương của mình PAID");

        // R2/Q2: billing-profile reads now need Money too; ordinary CRM navigation remains readable.
        assertEquals(ErrorCode.VIEW_NOT_PERMITTED,
                assertThrows(AppException.class, () -> billingProfileService.getBillingProfiles(a, ws)).getErrorCode());
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws, a, "VIEW_MONEY");
        assertDoesNotThrow(() -> billingProfileService.getBillingProfiles(a, ws));
        assertDoesNotThrow(() -> clientService.getClients(a, ws));
    }

    @Test
    void aProfileAdminWhoIsOnlyWorkspaceAdminStillWritesProfileLevelData() {
        Fixture f = fixture("n46pa");
        String ws = f.workspace().getId();
        User profileAdmin = newUser("n46pa_admin");
        profileAccessRepository.save(ProfileAccess.builder().userId(profileAdmin.getId()).profileId(f.profile().getId())
                .role(ProfileRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(profileAdmin.getId()).workspaceId(ws)
                .role(WorkspaceRole.ADMIN).build());
        String p = profileAdmin.getId();
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws, p, "VIEW_MONEY");

        assertDoesNotThrow(() -> billingProfileService.createBillingProfile(p, ws, billingRequest("Admin account")));
        assertDoesNotThrow(() -> clientService.createClient(p, ws, clientRequest("Admin client", null)));
        String period = lockedPeriodPaying(f, profileAdmin).getId();
        assertDoesNotThrow(() -> payrollPaymentService.recordPayment(p, ws, period, payment(p)));
        assertDoesNotThrow(() -> payrollPaymentService.revertPayment(p, ws, period, p, "recorded twice"));
        assertDoesNotThrow(() -> payrollBonusService.unlock(p, ws, period));
    }

    /**
     * AF B2 (N46 (3)) carried over to payroll periods: "any userId" still cannot be marked PAID. Since round A the rule is the
     * period's snapshot, not the current membership (plan §5 H2 — a removed editor stays payable): someone the snapshot does
     * not pay is refused with PAYROLL_NO_COMPLETED_TASKS and nothing is written.
     */
    @Test
    void confirmingAPaymentForSomeoneOutsideThePeriodSnapshotIsRejected() {
        Fixture f = fixture("n46m");
        String ws = f.workspace().getId();
        User outsider = newUser("n46m_outsider");
        String period = lockedPeriodPaying(f, f.owner()).getId();

        AppException ex = assertThrows(AppException.class,
                () -> payrollPaymentService.recordPayment(f.owner().getId(), ws, period, payment(outsider.getId())));

        assertEquals(ErrorCode.PAYROLL_NO_COMPLETED_TASKS, ex.getErrorCode());
        assertTrue(payrollRepository.findByWorkspaceIdAndPayrollPeriodIdAndUserIdOrderByCreatedAtDesc(ws, period,
                outsider.getId()).isEmpty());
    }

    /** A LOCKED period whose snapshot owes each of {@code payees} 100 (one TASK row each). */
    private PayrollPeriod lockedPeriodPaying(Fixture f, User... payees) {
        PayrollPeriod period = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(f.workspace().getId())
                .profileId(f.profile().getId()).name("Locked " + UUID.randomUUID()).status(PayrollPeriodStatus.LOCKED)
                .lockedAt(LocalDateTime.now()).lockedById(f.owner().getId()).build());
        for (User payee : payees) {
            payrollPeriodItemRepository.save(PayrollPeriodItem.builder().payrollPeriodId(period.getId())
                    .workspaceId(f.workspace().getId()).kind(PayrollPeriodItemKind.TASK).taskId(UUID.randomUUID().toString())
                    .assigneeId(payee.getId()).valueVnd(BigDecimal.valueOf(100)).build());
        }
        return period;
    }

    // =====================================================================================================
    // fixtures
    // =====================================================================================================

    private record Fixture(User owner, User workspaceAdmin, Profile profile, Workspace workspace) {
    }

    /** Chủ profile (Profile OWNER + Workspace OWNER) và một Workspace ADMIN chỉ có {@code ProfileRole.USER}. */
    private Fixture fixture(String tag) {
        User owner = newUser(tag + "_owner");
        User workspaceAdmin = newUser(tag + "_wsadmin");
        Profile profile = profileRepository.save(Profile.builder().name("N46_" + tag + "_" + UUID.randomUUID()).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(workspaceAdmin.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("Tháng 8/2026").profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).cycleMonth(8).cycleYear(2026).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(workspaceAdmin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        return new Fixture(owner, workspaceAdmin, profile, ws);
    }

    private User newUser(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com").role(UserRole.USER).sessionVersion(0).build());
    }

    private static BillingProfileRequest billingRequest(String name) {
        return BillingProfileRequest.builder().profileName(name).beneficiaryName("ABC Co").bankName("Vietcombank")
                .accountNumber("00112233").swiftCode("BFTVVNVX").address("123 St").currency("USD").isDefault(false).build();
    }

    private static CreateClientRequest clientRequest(String name, Integer parentId) {
        return CreateClientRequest.builder().name(name).parentId(parentId).build();
    }

    private static RecordPayrollPaymentRequest payment(String userId) {
        return RecordPayrollPaymentRequest.builder().userId(userId).build();
    }

    /** Ô đạt khi và chỉ khi ném {@code PROFILE_ACCESS_DENIED}; mọi kết cục khác được gom lại để lượt đỏ liệt kê đủ các ô hở. */
    private static void denied(List<String> leaks, String cell, Executable call) {
        try {
            call.execute();
            leaks.add(cell + " (không bị chặn)");
        } catch (AppException e) {
            if (e.getErrorCode() != ErrorCode.PROFILE_ACCESS_DENIED) {
                leaks.add(cell + " (" + e.getErrorCode() + ")");
            }
        } catch (Throwable other) {
            throw new AssertionError("ô [" + cell + "] ném lỗi ngoài dự kiến", other);
        }
    }
}
