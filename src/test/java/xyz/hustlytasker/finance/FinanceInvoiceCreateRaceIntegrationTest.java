package xyz.hustlytasker.finance;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * F14 Giai đoạn D — the race F14 checklist §3 cụm 2 names explicitly (msg#23-25): "the pre-transaction
 * {@code countByIdInAndInvoiceStatus} at msg#19 is a fast path only; the authoritative check is the
 * atomic {@code claimUnbilledTasksForInvoice} inside the transaction." Same shape as F13's
 * {@code PayrollBonusCalculationRaceIntegrationTest}: N simultaneous {@code createInvoiceRecord} calls for
 * the SAME task set must produce exactly one winner (200) and every loser must fail with
 * {@code FINANCE_CONCURRENT_INVOICE} (1205/409) — or, when it arrives after the winner already committed,
 * {@code FINANCE_TASK_ALREADY_INVOICED} (1204/400) from the pre-check — never a duplicated claim or a
 * partially-applied invoice.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class FinanceInvoiceCreateRaceIntegrationTest {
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
    @Autowired private BillingProfileRepository billingProfileRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private JdbcTemplate jdbc;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    @Test
    void exactlyOneOfManySimultaneousInvoiceCreationsClaimsTheSameTaskSet() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("F14RaceProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("F14Race_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
        // Client has no Java write path for INSERT (client::service only ever UPDATEs depositBalance,
        // D2) and its entity deliberately doesn't map createdAt/updatedAt — raw JDBC insert, same
        // precedent PortalInvoicePdfIntegrationTest already established for seeding a Client row.
        Integer clientId = jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"depositBalance\", \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', ?, now()) RETURNING id",
                Integer.class, "F14RaceClient_" + UUID.randomUUID(), profile.getId(), BigDecimal.ZERO);
        BillingProfile billingProfile = billingProfileRepository.save(BillingProfile.builder()
                .profileName("Default").beneficiaryName("ABC").bankName("VCB").accountNumber("123")
                .profileId(profile.getId()).build());

        Task t1 = taskRepository.save(Task.builder().title("F14 race task 1").workspaceId(ws.getId())
                .clientId(clientId).status(TaskStatusCatalog.COMPLETED).jobPriceUSD(BigDecimal.valueOf(100))
                .invoiceStatus(InvoiceTaskStatus.UNBILLED).isArchived(false).version(0).build());
        Task t2 = taskRepository.save(Task.builder().title("F14 race task 2").workspaceId(ws.getId())
                .clientId(clientId).status(TaskStatusCatalog.COMPLETED).jobPriceUSD(BigDecimal.valueOf(200))
                .invoiceStatus(InvoiceTaskStatus.UNBILLED).isArchived(false).version(0).build());

        int concurrency = 5;
        List<String> bearers = IntStream.range(0, concurrency).mapToObj(i -> {
            User admin = userRepository.save(User.builder()
                    .username("f14_race_admin_" + i + "_" + UUID.randomUUID()).email("f14race" + i + "@example.com")
                    .role(UserRole.USER).sessionVersion(0).build());
            xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                    .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
            return bearerFor(admin);
        }).collect(Collectors.toList());

        String body = "{\"clientId\":" + clientId + ",\"taskIds\":[\"" + t1.getId() + "\",\"" + t2.getId()
                + "\"],\"billingProfileId\":\"" + billingProfile.getId()
                + "\",\"requestedDepositDeduction\":0}";

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        CountDownLatch startingGate = new CountDownLatch(1);
        try {
            List<Future<String>> futures = bearers.stream()
                    .map(bearer -> pool.submit(() -> {
                        startingGate.await();
                        MockHttpServletRequestBuilder req = post("/api/v1/workspaces/" + ws.getId() + "/finance/invoices")
                                .with(csrf()).header("Authorization", bearer)
                                .contentType(MediaType.APPLICATION_JSON).content(body);
                        MvcResult result = mockMvc.perform(req).andReturn();
                        Integer code = com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(), "$.code");
                        return result.getResponse().getStatus() + "/" + code;
                    }))
                    .collect(Collectors.toList());

            startingGate.countDown();

            List<String> outcomes = futures.stream().map(f -> {
                try {
                    return f.get(20, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).collect(Collectors.toList());

            long successCount = outcomes.stream().filter(o -> o.startsWith("200/")).count();
            // Người thua có HAI cách thua hợp lệ, tuỳ lúc request tới so với lúc người thắng commit (sửa 2026-09-11,
            // CI dev `e0f4f1d` đỏ với [200, 409, 400, 400, 409]):
            //  - tới pre-check TRƯỚC khi người thắng commit ⇒ thua ở claim nguyên tử ⇒ FINANCE_CONCURRENT_INVOICE 409/1205;
            //  - tới SAU khi người thắng đã commit ⇒ pre-check `rejectIfAnyAlreadyInvoiced` chặn luôn ⇒
            //    FINANCE_TASK_ALREADY_INVOICED 400/1204.
            // Máy dev đủ nhanh để cả 4 luôn rơi vào nhánh đầu; runner CI 2 vCPU thì không. Thứ test này ghim là
            // "không có 200 thứ hai và không lỗi lạ", không phải thời điểm các thread tới.
            long lostRaceCount = outcomes.stream().filter(o -> o.equals("409/1205") || o.equals("400/1204")).count();

            assertEquals(1, successCount,
                    "đúng 1 request tạo invoice thành công dù " + concurrency + " admin cùng bấm. Kết quả thật: " + outcomes);
            assertEquals(concurrency - 1, lostRaceCount,
                    "mọi request còn lại phải thua race bằng 409/1205 hoặc 400/1204 — không 200 thứ hai, không lỗi lạ. "
                            + "Kết quả thật: " + outcomes);
        } finally {
            pool.shutdown();
        }

        // Exactly one Invoice row for this client, and both tasks claimed by that SAME invoice — not
        // split between two winners, not left dangling UNBILLED.
        List<Invoice> invoices = invoiceRepository.findByWorkspaceIdAndClientIdOrderByIssueDateDesc(
                ws.getId(), clientId);
        assertEquals(1, invoices.size());
        String winnerInvoiceId = invoices.get(0).getId();

        Task reloadedT1 = taskRepository.findById(t1.getId()).orElseThrow();
        Task reloadedT2 = taskRepository.findById(t2.getId()).orElseThrow();
        assertEquals(InvoiceTaskStatus.INVOICED, reloadedT1.getInvoiceStatus());
        assertEquals(InvoiceTaskStatus.INVOICED, reloadedT2.getInvoiceStatus());
        assertEquals(winnerInvoiceId, reloadedT1.getInvoiceId());
        assertEquals(winnerInvoiceId, reloadedT2.getInvoiceId());
    }
}
