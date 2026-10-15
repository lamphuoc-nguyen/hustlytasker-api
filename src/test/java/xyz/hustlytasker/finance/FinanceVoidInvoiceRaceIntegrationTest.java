package xyz.hustlytasker.finance;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.entity.InvoiceStatus;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * F14 Giai đoạn D — proves out the exact mechanism checklist §4 prescribes for {@code voidInvoice}: a fast
 * pre-check OUTSIDE the transaction, then {@code pg_advisory_xact_lock} keyed on the invoice id BEFORE a
 * re-read/re-check inside it — "đảm bảo hoàn cọc tối đa MỘT lần dưới race." A single-threaded test proves
 * nothing about this; only real concurrency does. N simultaneous {@code voidInvoice} calls on the SAME
 * invoice must produce exactly one winner (200, deposit refunded once, tasks reversed once) and every
 * loser must fail with {@code FINANCE_INVOICE_ALREADY_VOID} (1208/400) — never a double refund.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class FinanceVoidInvoiceRaceIntegrationTest {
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

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private JdbcTemplate jdbc;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    @Test
    void exactlyOneOfManySimultaneousVoidsRefundsTheDepositOnce() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("F14VoidRaceProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("F14VoidRace_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
        // Raw JDBC — Client has no Java write path for INSERT and doesn't map createdAt/updatedAt,
        // same precedent PortalInvoicePdfIntegrationTest established for seeding a Client row.
        Integer clientId = jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"depositBalance\", \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', ?, now()) RETURNING id",
                Integer.class, "F14VoidRaceClient_" + UUID.randomUUID(), profile.getId(), BigDecimal.ZERO);

        Task task = taskRepository.save(Task.builder().title("F14 void race task").workspaceId(ws.getId())
                .clientId(clientId).status(TaskStatusCatalog.COMPLETED).jobPriceUSD(BigDecimal.valueOf(150))
                .invoiceStatus(InvoiceTaskStatus.UNBILLED).isArchived(false).version(0).build());

        Invoice invoice = invoiceRepository.save(Invoice.builder().invoiceNumber("INV-2026-VOIDRACE")
                .clientId(clientId).workspaceId(ws.getId()).createdBy("seed").issueDate(LocalDateTime.now())
                .subtotalAmount(BigDecimal.valueOf(150)).depositDeducted(BigDecimal.valueOf(40))
                .taxPercent(BigDecimal.ZERO).taxAmount(BigDecimal.ZERO).totalDue(BigDecimal.valueOf(150))
                .status(InvoiceStatus.SENT).billingSnapshot("{}").clientDepositDeducted(BigDecimal.valueOf(40))
                .build());
        task.setInvoiceId(invoice.getId());
        task.setInvoiceStatus(InvoiceTaskStatus.INVOICED);
        taskRepository.save(task);

        int concurrency = 5;
        List<String> bearers = IntStream.range(0, concurrency).mapToObj(i -> {
            User admin = userRepository.save(User.builder()
                    .username("f14_voidrace_admin_" + i + "_" + UUID.randomUUID())
                    .email("f14voidrace" + i + "@example.com").role(UserRole.USER).sessionVersion(0).build());
            xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                    .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
            return bearerFor(admin);
        }).collect(Collectors.toList());

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch startingGate = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = bearers.stream()
                    .map(bearer -> pool.submit(() -> {
                        startingGate.await();
                        MvcResult result = mockMvc.perform(post("/api/v1/workspaces/" + ws.getId()
                                        + "/finance/invoices/" + invoice.getId() + "/void")
                                        .with(csrf()).header("Authorization", bearer))
                                .andReturn();
                        return result.getResponse().getStatus();
                    }))
                    .collect(Collectors.toList());

            startingGate.countDown();

            List<Integer> statuses = futures.stream().map(f -> {
                try {
                    return f.get(20, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).collect(Collectors.toList());

            long successCount = statuses.stream().filter(s -> s == 200).count();
            long alreadyVoidCount = statuses.stream().filter(s -> s == 400).count();

            assertEquals(1, successCount,
                    "đúng 1 request void thành công dù " + concurrency + " admin cùng bấm. Kết quả thật: " + statuses);
            assertEquals(concurrency - 1, alreadyVoidCount,
                    "tất cả request còn lại phải nhận FINANCE_INVOICE_ALREADY_VOID/400, không phải 200 thứ hai");
        } finally {
            pool.shutdown();
        }

        // The deposit must be refunded EXACTLY once — a lost-lock bug would double- or triple-refund.
        Client reloadedClient = clientRepository.findById(clientId).orElseThrow();
        assertEquals(0, BigDecimal.valueOf(40).compareTo(reloadedClient.getDepositBalance()),
                "clientDepositDeducted (40) must be refunded exactly once, not " + concurrency + " times");

        Task reloadedTask = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(InvoiceTaskStatus.UNBILLED, reloadedTask.getInvoiceStatus());
        assertTrue(reloadedTask.getInvoiceId() == null, "task must be unlinked from the voided invoice");

        Invoice reloadedInvoice = invoiceRepository.findById(invoice.getId()).orElseThrow();
        assertEquals(InvoiceStatus.VOID, reloadedInvoice.getStatus());
    }
}
