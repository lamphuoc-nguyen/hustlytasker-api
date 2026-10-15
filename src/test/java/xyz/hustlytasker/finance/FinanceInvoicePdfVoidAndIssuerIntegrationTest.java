package xyz.hustlytasker.finance;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.finance.dto.response.InvoiceResponse;
import xyz.hustlytasker.finance.entity.BillingProfile;
import xyz.hustlytasker.finance.repository.BillingProfileRepository;
import xyz.hustlytasker.finance.service.InvoiceService;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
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
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * QA R3 VQ-07 (2026-10-09), real Postgres, both PDF routes — the client portal ({@code GET /api/v1/portal/share/{token}/
 * invoices/{id}/pdf}) and the admin one ({@code POST /api/v1/finance/invoices/generate-pdf}).
 * <ul>
 *   <li>A voided invoice's PDF says VOID (title + watermark) and shows no amount due ("Voided — nothing is due"): no Total
 *       Due row, no payment instructions.</li>
 *   <li>The issuer printed at the top comes from the snapshot frozen at issue ({@code Invoice.billingSnapshot}), not the
 *       live agency profile: renaming the agency afterwards does not change an issued invoice.</li>
 *   <li>V79 freezes the issuer of invoices issued before this change (their snapshot had no issuer) at the name the agency
 *       has when V79 runs.</li>
 * </ul>
 * The first two compile against the code before the fix (HTTP + PDF text only): run there they are red.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class FinanceInvoicePdfVoidAndIssuerIntegrationTest {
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
    @Autowired private JwtUtil jwtUtil;
    @Autowired private InvoiceService invoiceService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private BillingProfileRepository billingProfileRepository;
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private JdbcTemplate jdbc;

    /** One IP per portal call — the portal PDF route is rate limited per IP (see PortalInvoicePdfIntegrationTest). */
    private static final AtomicInteger NEXT_IP = new AtomicInteger();

    private static String isolatedIp() {
        int n = NEXT_IP.incrementAndGet();
        return "198.51." + (100 + n / 250) + "." + (1 + n % 250);
    }

    private record Fixture(User admin, Profile profile, String workspaceId, String billingProfileId, Integer clientId,
                           String portalToken) {
    }

    private Fixture fixture(String agencyName) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Profile profile = profileRepository.save(Profile.builder().name(agencyName).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("PDFWS_" + suffix)
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        User admin = userRepository.save(User.builder().username("pdf_" + suffix)
                .email("pdf_" + suffix + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
        BillingProfile bp = billingProfileRepository.save(BillingProfile.builder().profileName("Default")
                .beneficiaryName("NGUYEN VAN A").bankName("Vietcombank").accountNumber("0011223344")
                .swiftCode("BFTVVNVX").currency("USD").profileId(profile.getId()).build());
        Integer clientId = jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"depositBalance\", \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', 0, now()) RETURNING id",
                Integer.class, "PdfClient_" + suffix, profile.getId());
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId).profileId(profile.getId())
                .createdAt(LocalDateTime.now()).build());
        return new Fixture(admin, profile, ws.getId(), bp.getId(), clientId, raw);
    }

    private InvoiceResponse issue(Fixture f, String price) {
        String taskId = taskRepository.save(Task.builder().title("Edit " + UUID.randomUUID().toString().substring(0, 6))
                .workspaceId(f.workspaceId()).clientId(f.clientId()).status(TaskStatusCatalog.COMPLETED)
                .jobPriceUSD(new BigDecimal(price)).invoiceStatus(InvoiceTaskStatus.UNBILLED)
                .isArchived(false).version(0).build()).getId();
        return invoiceService.createInvoiceRecord(f.admin().getId(), f.workspaceId(), CreateInvoiceRequest.builder()
                .clientId(f.clientId()).taskIds(List.of(taskId)).billingProfileId(f.billingProfileId())
                .requestedDepositDeduction(BigDecimal.ZERO).build());
    }

    private String portalPdf(Fixture f, String invoiceId) throws Exception {
        byte[] pdf = mockMvc.perform(get("/api/v1/portal/share/" + f.portalToken() + "/invoices/" + invoiceId + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        return text(pdf);
    }

    /** What the web app sends today: the figures it holds for the invoice (never a status). */
    private String adminPdf(Fixture f, InvoiceResponse invoice, String price) throws Exception {
        String body = "{\"workspaceId\":\"" + f.workspaceId() + "\",\"invoiceNumber\":\"" + invoice.getInvoiceNumber()
                + "\",\"subtotal\":" + price + ",\"totalDue\":" + price + ",\"currency\":\"USD\","
                + "\"billing\":{\"beneficiaryName\":\"NGUYEN VAN A\",\"bankName\":\"Vietcombank\","
                + "\"accountNumber\":\"0011223344\",\"currency\":\"USD\"},"
                + "\"items\":[{\"description\":\"Edit\",\"quantity\":1,\"unitPrice\":" + price + ",\"amount\":" + price
                + "}]}";
        byte[] pdf = mockMvc.perform(post("/api/v1/finance/invoices/generate-pdf")
                        .with(csrf())
                        .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(
                                f.admin().getId(), f.admin().getRole().name(), f.admin().getSessionVersion()))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        return text(pdf);
    }

    private static String text(byte[] pdf) throws Exception {
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        return new PdfTextExtractor(new PdfReader(pdf)).getTextFromPage(1);
    }

    private static String shortName(String prefix) {
        return prefix + " " + UUID.randomUUID().toString().substring(0, 6);
    }

    @Test
    void aVoidedInvoicePdfSaysVoidAndShowsNothingDue_onThePortalAndTheAdminRoute() throws Exception {
        Fixture f = fixture(shortName("Lumen"));
        InvoiceResponse invoice = issue(f, "300");
        invoiceService.voidInvoice(f.admin().getId(), f.workspaceId(), invoice.getId());

        for (String text : List.of(portalPdf(f, invoice.getId()), adminPdf(f, invoice, "300"))) {
            assertThat(text).as(text.replace('\n', '|'))
                    .contains("VOID", "Voided", "nothing is due", invoice.getInvoiceNumber())
                    .doesNotContain("Total Due")
                    .doesNotContain("PAYMENT INFORMATION")
                    .doesNotContain("0011223344");
        }
    }

    @Test
    void anIssuedInvoiceKeepsTheIssuerItWasIssuedUnder_afterTheAgencyIsRenamed() throws Exception {
        String issuedUnder = shortName("Oldfox");
        Fixture f = fixture(issuedUnder);
        InvoiceResponse invoice = issue(f, "120");
        String renamedTo = shortName("Newowl");
        Profile profile = profileRepository.findById(f.profile().getId()).orElseThrow();
        profile.setName(renamedTo);
        profileRepository.save(profile);

        for (String text : List.of(portalPdf(f, invoice.getId()), adminPdf(f, invoice, "120"))) {
            assertThat(text).as(text.replace('\n', '|'))
                    .contains(issuedUnder)
                    .doesNotContain(renamedTo)
                    // Not voided: the ordinary invoice, unchanged.
                    .contains("INVOICE", "Total Due", "USD120.00", "PAYMENT INFORMATION", "0011223344")
                    .doesNotContain("VOID")
                    .doesNotContain("nothing is due");
        }
    }

    @Test
    void v79FreezesTheIssuerOfInvoicesIssuedBeforeIt() throws Exception {
        String agency = shortName("Legacy");
        Fixture f = fixture(agency);
        String id = UUID.randomUUID().toString();
        String number = "INV-LEGACY-" + UUID.randomUUID().toString().substring(0, 8);
        // An invoice issued before this change: its snapshot has the bank fields only.
        jdbc.update("INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", \"issueDate\", "
                        + "\"subtotalAmount\", \"depositDeducted\", \"taxPercent\", \"taxAmount\", \"totalDue\", status, "
                        + "\"billingSnapshot\", \"workspaceId\", \"profileId\", \"updatedAt\") "
                        + "VALUES (?, ?, ?, 'tester', now(), 45, 0, 0, 0, 45, 'SENT', ?::jsonb, ?, ?, now())",
                id, number, f.clientId(), "{\"beneficiaryName\":\"NGUYEN VAN A\",\"currency\":\"USD\"}",
                f.workspaceId(), f.profile().getId());

        String migration = new ClassPathResource(
                "db/migration/V79__payment_idempotency_key_and_invoice_issuer_snapshot.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        jdbc.execute(migration); // re-runnable by design (IF NOT EXISTS + only snapshots without an issuer)

        assertThat(jdbc.queryForObject("SELECT \"billingSnapshot\"->>'issuerName' FROM \"Invoice\" WHERE id = ?",
                String.class, id)).isEqualTo(agency);
        assertThat(jdbc.queryForObject("SELECT \"billingSnapshot\"->>'beneficiaryName' FROM \"Invoice\" WHERE id = ?",
                String.class, id)).isEqualTo("NGUYEN VAN A");

        Profile profile = profileRepository.findById(f.profile().getId()).orElseThrow();
        profile.setName(shortName("Renamed"));
        profileRepository.save(profile);
        jdbc.execute(migration); // a second run never overwrites a frozen issuer
        assertThat(jdbc.queryForObject("SELECT \"billingSnapshot\"->>'issuerName' FROM \"Invoice\" WHERE id = ?",
                String.class, id)).isEqualTo(agency);
        assertThat(portalPdf(f, id)).contains(agency);
    }
}
