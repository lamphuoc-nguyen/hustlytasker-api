package xyz.hustlytasker.portal;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F09 Giai đoạn E · cụm 5 (msg#45–55) — <b>nửa uỷ quyền</b> của đường tải PDF hoá đơn.
 *
 * <p>Phủ cả hai nửa: quyết định "ai được tải hoá đơn nào" (nửa mà một lỗi gây hậu quả tài chính) và
 * nhánh dựng PDF thật bằng OpenPDF.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PortalInvoicePdfIntegrationTest {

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
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private JdbcTemplate jdbc;

    private ch.qos.logback.classic.Logger auditLogger;
    private ListAppender<ILoggingEvent> auditAppender;

    @BeforeEach
    void setUpAuditCapture() {
        auditLogger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("AUTH_AUDIT");
        auditAppender = new ListAppender<>();
        auditAppender.start();
        auditLogger.addAppender(auditAppender);
    }

    @AfterEach
    void tearDownAuditCapture() {
        auditLogger.detachAppender(auditAppender);
    }

    private String auditLines() {
        return auditAppender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
    }

    private static final String BASE = "/api/v1/portal/share/";

    /**
     * Mỗi lời gọi một IP KHÁC — không ngẫu nhiên. Test rate limit ở dưới đốt cạn trần 10/300s của một IP; bản cũ bốc ngẫu nhiên 1
     * trong 250 IP nên thỉnh thoảng một test sau trong lớp bốc trúng đúng IP đó và nhận 429 (đỏ giả ở full suite 2026-09-11,
     * {@code anInvoiceWithNoStoredFileFallsToTheRenderBranch}; `OPEN_ITEMS` N37).
     */
    private static final java.util.concurrent.atomic.AtomicInteger NEXT_IP = new java.util.concurrent.atomic.AtomicInteger();

    private static String isolatedIp() {
        int n = NEXT_IP.incrementAndGet();
        return "203.0." + (113 + n / 250) + "." + (1 + n % 250);
    }

    private record Fixture(String token, Integer clientId, String workspaceId, String profileId) {
    }

    private Fixture fixture() {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', now()) RETURNING id",
                Integer.class, "C_" + UUID.randomUUID(), profile.getId());
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(client).profileId(profile.getId())
                .createdAt(LocalDateTime.now()).build());
        return new Fixture(raw, client, ws.getId(), profile.getId());
    }

    private String newInvoice(Integer clientId, String workspaceId, String status, String filePath) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", "
                        + "\"issueDate\", \"subtotalAmount\", \"depositDeducted\", \"taxPercent\", "
                        + "\"taxAmount\", \"totalDue\", status, \"filePath\", \"billingSnapshot\", "
                        + "\"workspaceId\", \"updatedAt\") "
                        + "VALUES (?, ?, ?, 'tester', now(), 45, 0, 0, 0, 45, ?::\"InvoiceStatus\", ?, "
                        + "'{}'::jsonb, ?, now())",
                id, "INV-" + UUID.randomUUID(), clientId, status, filePath, workspaceId);
        return id;
    }

    // ---- msg#50-51: file đã lưu ------------------------------------------------------------------

    @Test
    void anInvoiceWithAStoredFileRedirectsAndIsNeverCacheable() throws Exception {
        Fixture f = fixture();
        String id = newInvoice(f.clientId(), f.workspaceId(), "SENT", "https://files.example.com/inv/273.pdf");

        mockMvc.perform(get(BASE + f.token() + "/invoices/" + id + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://files.example.com/inv/273.pdf"))
                // msg#55 — tài liệu tài chính không được nằm lại ở proxy nào, kể cả trên redirect.
                .andExpect(header().string("Cache-Control", "private, no-store"));
    }

    /**
     * ⚠️ VOID <b>không</b> bị 404 — nó chỉ mất đường tắt tới file đã lưu và phải dựng lại (msg#52).
     * Đây là chỗ rất dễ port sai thành "VOID thì chặn", điều diagram không hề nói.
     */
    @Test
    void aVoidInvoiceLosesTheShortcutButIsNotBlocked() throws Exception {
        Fixture f = fixture();
        String id = newInvoice(f.clientId(), f.workspaceId(), "VOID", "https://files.example.com/inv/void.pdf");

        mockMvc.perform(get(BASE + f.token() + "/invoices/" + id + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().string("Cache-Control", "private, no-store"));
    }

    @Test
    void anInvoiceWithNoStoredFileFallsToTheRenderBranch() throws Exception {
        Fixture f = fixture();
        String id = newInvoice(f.clientId(), f.workspaceId(), "SENT", null);

        byte[] pdf = mockMvc.perform(get(BASE + f.token() + "/invoices/" + id + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andReturn().getResponse().getContentAsByteArray();
        // %PDF- là magic bytes thật của file PDF — khẳng định ra được FILE, không phải body rỗng 200.
        org.junit.jupiter.api.Assertions.assertTrue(pdf.length > 500, "PDF quá nhỏ, nhiều khả năng rỗng");
        org.junit.jupiter.api.Assertions.assertEquals("%PDF-",
                new String(pdf, 0, 5, java.nio.charset.StandardCharsets.US_ASCII));
    }

    /**
     * OC F1 (BG6) — D-OC-4: tờ hoá đơn khách tải về đứng tên AGENCY phát hành (cùng tên cổng khách đang hiện), không phải
     * chữ "Agency Manager" in cứng. Không phụ thuộc gói: đây là sửa lỗi, không phải tính năng white-label.
     */
    @Test
    void theRenderedInvoiceIsHeadedByTheIssuingAgency() throws Exception {
        Fixture f = fixture();
        String agencyName = profileRepository.findById(f.profileId()).orElseThrow().getName();
        String id = newInvoice(f.clientId(), f.workspaceId(), "SENT", null);
        // QA R3 VQ-07: the issuer is read from the snapshot frozen at issue (createInvoiceRecord writes it; V79 wrote it into
        // invoices issued before), never from the live agency profile — this raw-SQL invoice carries it like a real one.
        // Renaming the agency after issue: FinanceInvoicePdfVoidAndIssuerIntegrationTest.
        jdbc.update("UPDATE \"Invoice\" SET \"billingSnapshot\" = jsonb_build_object('issuerName', ?::text) WHERE id = ?",
                agencyName, id);

        byte[] pdf = mockMvc.perform(get(BASE + f.token() + "/invoices/" + id + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(
                new com.lowagie.text.pdf.PdfReader(pdf)).getTextFromPage(1);
        org.junit.jupiter.api.Assertions.assertTrue(text.contains(agencyName),
                "PDF phải đứng tên agency \"" + agencyName + "\" — chữ đọc được: " + text.replace('\n', '|'));
        org.junit.jupiter.api.Assertions.assertFalse(text.contains("Agency Manager"),
                "PDF còn in cứng \"Agency Manager\": " + text.replace('\n', '|'));
    }

    /** `filePath` legacy chưa xác minh định dạng — một khoá tương đối không được đem làm Location. */
    @Test
    void aRelativeStoredPathIsNotUsedAsARedirectTarget() throws Exception {
        Fixture f = fixture();
        String id = newInvoice(f.clientId(), f.workspaceId(), "SENT", "invoices/2026/273.pdf");

        mockMvc.perform(get(BASE + f.token() + "/invoices/" + id + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(header().string("Content-Type", "application/pdf"));
    }

    // ---- msg#49: phạm vi ------------------------------------------------------------------------

    @Test
    void anInvoiceOfAnotherClientIsIndistinguishableFromOneThatDoesNotExist() throws Exception {
        Fixture mine = fixture();
        Fixture other = fixture();
        String foreign = newInvoice(other.clientId(), other.workspaceId(), "SENT", "https://x/y.pdf");

        // hoá đơn có thật nhưng của khách khác
        mockMvc.perform(get(BASE + mine.token() + "/invoices/" + foreign + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));

        // id bịa hoàn toàn — PHẢI ra đúng cùng một mã, nếu không endpoint thành máy dò id hoá đơn
        mockMvc.perform(get(BASE + mine.token() + "/invoices/" + UUID.randomUUID() + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    @Test
    void anInvoiceInATrashedWorkspaceIsOutOfScopeEvenForItsOwnClient() throws Exception {
        Fixture f = fixture();
        Workspace trashed = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(f.profileId())
                .status(WorkspaceStatus.SOFT_DELETED).marketplaceOpen(true).build());
        String id = newInvoice(f.clientId(), trashed.getId(), "SENT", "https://x/y.pdf");

        mockMvc.perform(get(BASE + f.token() + "/invoices/" + id + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    // ---- msg#48: rate limit — 429 Ở ĐÂY, khác hẳn cổng ------------------------------------------

    @Test
    void exceedingTheInvoiceLimitReturns429NotTheUniform404UnlikeTheGate() throws Exception {
        Fixture f = fixture();
        String id = newInvoice(f.clientId(), f.workspaceId(), "SENT", "https://x/y.pdf");
        String ip = isolatedIp();

        // 10/300s: gọi tới khi bị chặn.
        int lastStatus = 0;
        for (int i = 0; i < 14; i++) {
            lastStatus = mockMvc.perform(get(BASE + f.token() + "/invoices/" + id + "/pdf")
                            .header("X-Forwarded-For", ip))
                    .andReturn().getResponse().getStatus();
            if (lastStatus == 429) {
                break;
            }
        }
        org.junit.jupiter.api.Assertions.assertEquals(429, lastStatus,
                "cụm 5 phải trả 429 khi vượt trần — cố ý NGƯỢC với cổng, nơi rate-limit ra 404 đồng nhất");
    }

    @Test
    void abadTokenOnTheInvoiceRouteStillReturnsTheGatesUniform404() throws Exception {
        mockMvc.perform(get(BASE + UUID.randomUUID().toString().replace("-", "")
                        + "/invoices/" + UUID.randomUUID() + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    /** Dựng một tờ ĐẦY ĐỦ (có dòng + có khối ngân hàng) để đối chiếu bố cục với hoá đơn thật. */
    @Test
    void aFullyPopulatedInvoiceRendersEveryBlockOfTheRealLayout() throws Exception {
        Fixture f = fixture();
        String id = UUID.randomUUID().toString();
        String snap = "{\"beneficiaryName\":\"DOAN VAN NHAT HUY\",\"bankName\":\"Vietcombank\","
                + "\"accountNumber\":\"1062074096\",\"swiftCode\":\"BFTVVNVX\","
                + "\"address\":\"289 Ton Duc Thang, Hoi An\",\"currency\":\"$\"}";
        jdbc.update("INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", "
                        + "\"issueDate\", \"subtotalAmount\", \"depositDeducted\", \"taxPercent\", "
                        + "\"taxAmount\", \"totalDue\", status, \"billingSnapshot\", \"workspaceId\", \"updatedAt\") "
                        + "VALUES (?, 'INV-2026-273', ?, 'tester', now(), 45, 0, 0, 0, 45, 'SENT', ?::jsonb, ?, now())",
                id, f.clientId(), snap, f.workspaceId());
        jdbc.update("INSERT INTO \"InvoiceItem\" (id, \"invoiceId\", description, quantity, \"unitPrice\", amount) "
                        + "VALUES (?, ?, 'Production services [Ronda]', 1, 45, 45)",
                UUID.randomUUID().toString(), id);

        byte[] pdf = mockMvc.perform(get(BASE + f.token() + "/invoices/" + id + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andReturn().getResponse().getContentAsByteArray();

        org.junit.jupiter.api.Assertions.assertEquals("%PDF-",
                new String(pdf, 0, 5, java.nio.charset.StandardCharsets.US_ASCII));
        // Đọc lại CHỮ trên tờ PDF và đối chiếu từng khối — nếu renderer lặng lẽ bỏ qua items hoặc
        // billing thì khối tương ứng biến mất và test này đỏ.
        //
        // ⚠️ Bản đầu (2026-08-28) đo bằng kích thước byte (`> 1500`) và đỏ trên CI 2026-09-09 dù PDF
        // đúng: tờ đầy đủ chỉ nặng ~1506 byte (tờ rỗng ~1264), và stream nội dung nén Flate lệch vài
        // byte theo ngày phát hành / timestamp — hôm đó ra đúng 1500. Kích thước không phải bằng
        // chứng về bố cục; chữ mới là.
        String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(
                new com.lowagie.text.pdf.PdfReader(pdf)).getTextFromPage(1);
        for (String expected : new String[]{
                "INVOICE", "INV-2026-273", "BILL TO",
                "DESCRIPTION", "Production services [Ronda]", "$45.00",
                "Subtotal", "Total Due",
                "PAYMENT INFORMATION", "DOAN VAN NHAT HUY", "Vietcombank", "1062074096", "BFTVVNVX",
                "289 Ton Duc Thang, Hoi An"}) {
            org.junit.jupiter.api.Assertions.assertTrue(text.contains(expected),
                    "PDF đầy đủ thiếu \"" + expected + "\" — chữ đọc được: " + text.replace('\n', '|'));
        }
    }

    // ---- msg#50/#54: audit share_link.invoice_downloaded ------------------------------------------

    /**
     * Phát hiện thiếu lúc dựng bảng rule×path Giai đoạn F (2026-08-27): cụm 5 có audit cho MỌI nhánh
     * khác (rate limit, phạm vi) nhưng chưa từng ghi đúng dòng mà chính diagram đặt tên ở msg#50/#54.
     * Một request cho mỗi nhánh phục vụ, phân biệt bằng {@code mode}.
     */
    @Test
    void servingTheStoredFileWritesTheDownloadedAuditLineAsStored() throws Exception {
        Fixture f = fixture();
        String id = newInvoice(f.clientId(), f.workspaceId(), "SENT", "https://files.example.com/inv/273.pdf");

        mockMvc.perform(get(BASE + f.token() + "/invoices/" + id + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isFound());

        String audit = auditLines();
        org.junit.jupiter.api.Assertions.assertTrue(audit.contains("event=PORTAL_INVOICE_DOWNLOADED"), audit);
        org.junit.jupiter.api.Assertions.assertTrue(audit.contains("invoiceId=" + id), audit);
        org.junit.jupiter.api.Assertions.assertTrue(audit.contains("mode=STORED"), audit);
    }

    @Test
    void renderingOnDemandWritesTheDownloadedAuditLineAsGenerated() throws Exception {
        Fixture f = fixture();
        String id = newInvoice(f.clientId(), f.workspaceId(), "SENT", null);

        mockMvc.perform(get(BASE + f.token() + "/invoices/" + id + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk());

        String audit = auditLines();
        org.junit.jupiter.api.Assertions.assertTrue(audit.contains("event=PORTAL_INVOICE_DOWNLOADED"), audit);
        org.junit.jupiter.api.Assertions.assertTrue(audit.contains("invoiceId=" + id), audit);
        org.junit.jupiter.api.Assertions.assertTrue(audit.contains("mode=GENERATED"), audit);
    }
}
