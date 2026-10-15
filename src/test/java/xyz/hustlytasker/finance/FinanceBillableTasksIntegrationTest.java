package xyz.hustlytasker.finance;

import org.junit.jupiter.api.Test;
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
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.finance.dto.response.UnbilledTaskResponse;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.service.InvoiceService;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * QA R3 VQ-06 (2026-10-09), real Postgres — a cancelled or archived task is never billed.
 *
 * <p>ONE billable predicate ({@code TaskRepository.BILLABLE_TASK}: not archived, status not {@code Đã huỷ}/{@code Đã hủy}),
 * applied by the unbilled list, the preview and the atomic claim alike. An id of a cancelled/archived task sent straight to
 * the preview or to create (the UI never lists it) is refused with 1602 and nothing is written: no invoice, no claim, no
 * deposit taken. Status is NOT otherwise restricted (an In progress task stays billable, as today — owner question).
 *
 * <p>Written so it compiles against the code before the fix (codes compared as numbers): run there it is red.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class FinanceBillableTasksIntegrationTest {
    // This suite exercises payroll/finance with an explicitly authorized Supervisor (D6).
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;


    private static final int FINANCE_TASK_NOT_BILLABLE = 1602;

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

    @Autowired private InvoiceService invoiceService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private BillingProfileRepository billingProfileRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private JdbcTemplate jdbc;

    private record Fixture(String adminId, String workspaceId, String profileId, String billingProfileId,
                           Integer clientId) {
    }

    /** One task of each kind for one client. */
    private record Tasks(String completed, String inProgress, String cancelled, String archivedCompleted,
                         String cancelledNotArchived) {
        List<String> notBillable() {
            return List.of(cancelled, archivedCompleted, cancelledNotArchived);
        }
    }

    private Fixture fixture(String tag, BigDecimal deposit) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Profile profile = profileRepository.save(Profile.builder().name("BILL_" + tag + "_" + suffix).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("BILLWS_" + tag + "_" + suffix)
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username("bill_" + tag + "_" + suffix)
                .email("bill_" + tag + "_" + suffix + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
        BillingProfile bp = billingProfileRepository.save(BillingProfile.builder().profileName("Default")
                .beneficiaryName("ABC").bankName("VCB").accountNumber("123").currency("USD")
                .profileId(profile.getId()).build());
        Integer clientId = jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"depositBalance\", \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', ?, now()) RETURNING id",
                Integer.class, "BillClient_" + suffix, profile.getId(), deposit);
        return new Fixture(admin.getId(), ws.getId(), profile.getId(), bp.getId(), clientId);
    }

    private String task(Fixture f, String status, boolean archived) {
        return taskRepository.save(Task.builder().title("BILL task " + UUID.randomUUID()).workspaceId(f.workspaceId())
                .clientId(f.clientId()).status(status).jobPriceUSD(new BigDecimal("100"))
                .invoiceStatus(InvoiceTaskStatus.UNBILLED).isArchived(archived).version(0)
                .build()).getId();
    }

    private Tasks tasks(Fixture f) {
        return new Tasks(
                task(f, TaskStatusCatalog.COMPLETED, false),
                task(f, TaskStatusCatalog.IN_PROGRESS, false),
                // Cancel archives the task (E2), so a cancelled task normally carries both marks.
                task(f, TaskStatusCatalog.CANCELLED, true),
                task(f, TaskStatusCatalog.COMPLETED, true),
                // Cancelled without the archive mark (not written by today's code, but the status alone must refuse it). The
                // legacy spelling "Đã hủy" cannot be written any more (V7 CHECK), so it is covered by the unit test only.
                task(f, TaskStatusCatalog.CANCELLED, false));
    }

    private CreateInvoiceRequest request(Fixture f, List<String> taskIds, String deposit) {
        return CreateInvoiceRequest.builder().clientId(f.clientId()).taskIds(taskIds)
                .billingProfileId(f.billingProfileId()).requestedDepositDeduction(new BigDecimal(deposit)).build();
    }

    private Task reload(String taskId) {
        return taskRepository.findById(taskId).orElseThrow();
    }

    private long invoicesOfClient(Fixture f) {
        return jdbc.queryForObject("SELECT count(*) FROM \"Invoice\" WHERE \"clientId\" = ?", Long.class, f.clientId());
    }

    @Test
    void theUnbilledListShowsOnlyBillableTasks() {
        Fixture f = fixture("list", BigDecimal.ZERO);
        Tasks t = tasks(f);

        Set<String> listed = invoiceService.getUnbilledTasks(f.adminId(), f.workspaceId(), f.clientId()).stream()
                .map(UnbilledTaskResponse::getId)
                .collect(Collectors.toSet());

        assertEquals(Set.of(t.completed(), t.inProgress()), listed,
                "cancelled or archived tasks are not offered for billing");
    }

    @Test
    void thePreviewRefusesACancelledOrArchivedIdSentDirectly() {
        Fixture f = fixture("preview", BigDecimal.ZERO);
        Tasks t = tasks(f);

        for (String notBillable : t.notBillable()) {
            AppException ex = assertThrows(AppException.class, () -> invoiceService.calculateInvoicePreview(
                    f.adminId(), f.workspaceId(), request(f, List.of(t.completed(), notBillable), "0")));
            assertEquals(FINANCE_TASK_NOT_BILLABLE, ex.getErrorCode().getCode(), "task " + notBillable);
        }
        // The billable pair still previews.
        assertEquals(0, new BigDecimal("200").compareTo(invoiceService.calculateInvoicePreview(f.adminId(),
                f.workspaceId(), request(f, List.of(t.completed(), t.inProgress()), "0")).getSubtotalAmount()));
    }

    @Test
    void createRefusesAnArchivedOrCancelledIdSentDirectly_nothingIsWritten() {
        Fixture f = fixture("create", new BigDecimal("50"));
        Tasks t = tasks(f);

        for (String notBillable : t.notBillable()) {
            AppException ex = assertThrows(AppException.class, () -> invoiceService.createInvoiceRecord(
                    f.adminId(), f.workspaceId(), request(f, List.of(t.completed(), notBillable), "10")));
            assertEquals(FINANCE_TASK_NOT_BILLABLE, ex.getErrorCode().getCode(), "task " + notBillable);
            assertEquals(InvoiceTaskStatus.UNBILLED, reload(notBillable).getInvoiceStatus());
            assertNull(reload(notBillable).getInvoiceId());
        }
        assertEquals(InvoiceTaskStatus.UNBILLED, reload(t.completed()).getInvoiceStatus(), "the batch is all or nothing");
        assertEquals(0L, invoicesOfClient(f), "no invoice row");
        assertEquals(0, new BigDecimal("50").compareTo(
                clientRepository.findById(f.clientId()).orElseThrow().getDepositBalance()), "no deposit taken");

        // The billable tasks still bill.
        String invoiceId = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(),
                request(f, List.of(t.completed(), t.inProgress()), "10")).getId();
        assertEquals(invoiceId, reload(t.completed()).getInvoiceId());
        assertEquals(invoiceId, reload(t.inProgress()).getInvoiceId());
    }

    @Test
    void theAtomicClaimItselfSkipsCancelledAndArchivedTasks() {
        Fixture f = fixture("claim", BigDecimal.ZERO);
        Tasks t = tasks(f);
        String invoiceId = invoiceService.createInvoiceRecord(f.adminId(), f.workspaceId(),
                request(f, List.of(t.completed()), "0")).getId();

        int claimed = taskRepository.claimUnbilledTasksForInvoice(t.notBillable(), f.workspaceId(), invoiceId);

        assertEquals(0, claimed, "the last write refuses what the pre-checks refuse");
        for (String notBillable : t.notBillable()) {
            assertEquals(InvoiceTaskStatus.UNBILLED, reload(notBillable).getInvoiceStatus());
        }
    }
}
