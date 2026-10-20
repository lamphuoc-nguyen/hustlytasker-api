package xyz.hustlytasker.finance;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.finance.dto.response.InvoiceResponse;
import xyz.hustlytasker.finance.service.InvoiceService;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.support.AbstractIntegrationTest;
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

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Owner decisions 2026-10-19, end to end on the real routes (real Postgres, the shared test context): an invoice the legacy
 * app issued, once V100 has converted its presentation data, shows that data everywhere the new app shows an invoice — the
 * admin's invoice list, the client portal (JSON) and the PDF from both the portal and the admin route — with its
 * Vietnamese text intact (the embedded Noto Sans, question 1). A legacy invoice without any of those keys looks exactly as
 * before (same portal JSON, same PDF text), and a converted VOID invoice still asks for nothing.
 *
 * <p>The legacy rows are inserted as the legacy app wrote them, then V79 and V100 are run on them (both re-runnable by design;
 * on the cutover chain Flyway runs them in that order).
 */
class InvoiceLegacyPresentationIntegrationTest extends AbstractIntegrationTest {

    @Autowired private JdbcTemplate accessFixtureJdbc;
    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private InvoiceService invoiceService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private JdbcTemplate jdbc;

    /** One IP per portal call — the portal routes are rate limited per IP. */
    private static final AtomicInteger NEXT_IP = new AtomicInteger();

    private static String isolatedIp() {
        int n = NEXT_IP.incrementAndGet();
        return "198.18." + (100 + n / 250) + "." + (1 + n % 250);
    }

    /** The legacy billingSnapshot: the whole BillingProfile row, internal fields included, as the old modal sent it. */
    private static final String LEGACY_BILLING = "{\"id\":\"bp-legacy\",\"profileName\":\"Main\",\"beneficiaryName\":\"NGUYEN VAN A\","
            + "\"bankName\":\"Vietcombank\",\"accountNumber\":\"0011223344\",\"swiftCode\":\"BFTVVNVX\","
            + "\"address\":\"198 Tran Quang Khai\",\"currency\":\"$\",\"isDefault\":true,\"notes\":\"internal only\"}";

    /** What the old InvoiceModal froze as its presentationSnapshot (JSON escapes inside a plain SQL literal). */
    private static final String PRESENTATION = "{\"agencyName\":\"Ánh Dương Studio\",\"clientName\":\"Công ty TNHH Bình Minh\","
            + "\"clientAddress\":\"12 Lý Thường Kiệt\\nHoàn Kiếm, Hà Nội\",\"customTitle\":\"HOÁ ĐƠN THÁNG 9\","
            + "\"dueDateLabel\":\"Hạn thanh toán\",\"paymentLink\":\"https://pay.example.com/legacy-1\",\"currency\":\"$\"}";

    private record Fixture(User admin, String agency, String workspaceId, String profileId, Integer clientId,
                           String portalToken) {
    }

    private Fixture fixture() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String agency = "Lumen " + suffix;
        Profile profile = profileRepository.save(Profile.builder().name(agency).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("LEGWS_" + suffix)
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username("leg_" + suffix)
                .email("leg_" + suffix + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));
        Integer clientId = jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"depositBalance\", \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', 0, now()) RETURNING id",
                Integer.class, "Binh Minh live " + suffix, profile.getId());
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder().tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId).profileId(profile.getId()).createdAt(LocalDateTime.now()).build());
        return new Fixture(admin, agency, ws.getId(), profile.getId(), clientId, raw);
    }

    /** An invoice exactly as the legacy app wrote it: no issuer name in its billing snapshot, the editor columns empty. */
    private String legacyInvoice(Fixture f, String status, String clientSnapshot) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO \"Invoice\" (id, \"invoiceNumber\", \"clientId\", \"createdBy\", \"issueDate\", \"subtotalAmount\", "
                        + "\"depositDeducted\", \"taxPercent\", \"taxAmount\", \"totalDue\", status, \"billingSnapshot\", "
                        + "\"clientSnapshot\", \"workspaceId\", \"profileId\", \"createdAt\", \"updatedAt\") VALUES (?, ?, ?, 'legacy', "
                        + "'2026-08-24 10:00', 45, 0, 0, 0, 45, ?::\"InvoiceStatus\", ?::jsonb, ?::jsonb, ?, ?, "
                        + "'2026-08-24 10:00', '2026-08-24 10:00')",
                id, "INV-2026-L" + id.substring(0, 7).toUpperCase(), f.clientId(), status, LEGACY_BILLING, clientSnapshot,
                f.workspaceId(), f.profileId());
        jdbc.update("INSERT INTO \"InvoiceItem\" (id, \"invoiceId\", description, quantity, \"unitPrice\", amount) "
                + "VALUES (?, ?, 'Dựng phim — bản cuối', 1, 45, 45)", "it-" + id, id);
        return id;
    }

    /** V79 then V100, the order of the cutover chain (both re-runnable: rows they already handled are left alone). */
    private void convert() throws Exception {
        jdbc.execute(new ClassPathResource("db/migration/V79__payment_idempotency_key_and_invoice_issuer_snapshot.sql")
                .getContentAsString(StandardCharsets.UTF_8));
        jdbc.execute(new ClassPathResource("db/migration/V100__invoice_legacy_presentation_conversion.sql")
                .getContentAsString(StandardCharsets.UTF_8));
    }

    private String number(String id) {
        return jdbc.queryForObject("SELECT \"invoiceNumber\" FROM \"Invoice\" WHERE id = ?", String.class, id);
    }

    private InvoiceResponse listed(Fixture f, String id) {
        return invoiceService.getClientInvoices(f.admin().getId(), f.workspaceId(), f.clientId()).stream()
                .filter(i -> i.getId().equals(id)).findFirst().orElseThrow();
    }

    /** The invoice as the client portal's snapshot route returns it (the raw JSON node). */
    private JsonNode portalJson(Fixture f, String id) throws Exception {
        String body = mockMvc.perform(get("/api/v1/portal/share/" + f.portalToken()).header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode invoices = objectMapper.readTree(body).path("data").path("invoices");
        for (int i = 0; i < invoices.size(); i++) {
            if (id.equals(invoices.get(i).path("id").asString())) {
                return invoices.get(i);
            }
        }
        throw new AssertionError("invoice " + id + " not in the portal snapshot: " + body);
    }

    private String portalPdf(Fixture f, String id) throws Exception {
        byte[] pdf = mockMvc.perform(get("/api/v1/portal/share/" + f.portalToken() + "/invoices/" + id + "/pdf")
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        return text(pdf);
    }

    /** The admin route with the stored invoice's number: it prints the stored invoice (the payload figures are ignored). */
    private String adminPdf(Fixture f, String id) throws Exception {
        String body = "{\"workspaceId\":\"" + f.workspaceId() + "\",\"invoiceNumber\":\"" + number(id)
                + "\",\"subtotal\":45,\"totalDue\":45,\"currency\":\"USD\",\"items\":[{\"description\":\"x\",\"quantity\":1,"
                + "\"unitPrice\":45,\"amount\":45}]}";
        byte[] pdf = mockMvc.perform(post("/api/v1/finance/invoices/generate-pdf").with(csrf())
                        .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(f.admin().getId(),
                                f.admin().getRole().name(), f.admin().getSessionVersion()))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        return text(pdf);
    }

    private static String text(byte[] pdf) throws Exception {
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        return new PdfTextExtractor(new PdfReader(pdf)).getTextFromPage(1);
    }

    @Test
    void aConvertedLegacyInvoice_showsItsOwnPresentation_inTheListThePortalAndBothPdfs() throws Exception {
        Fixture f = fixture();
        String id = legacyInvoice(f, "SENT", PRESENTATION);
        // Before V100 the new app ignored the legacy keys: no title, no BILL TO name, the agency's own name.
        assertThat(portalPdf(f, id)).doesNotContain("Công ty TNHH Bình Minh").doesNotContain("HOÁ ĐƠN THÁNG 9");

        convert();

        InvoiceResponse listed = listed(f, id);
        assertThat(listed.getTitle()).isEqualTo("HOÁ ĐƠN THÁNG 9");
        assertThat(listed.getDueDateLabel()).isEqualTo("Hạn thanh toán");
        assertThat(listed.getPaymentLink()).isEqualTo("https://pay.example.com/legacy-1");
        assertThat(listed.getBillTo().getName()).isEqualTo("Công ty TNHH Bình Minh");
        assertThat(listed.getBillTo().getAddress()).isEqualTo("12 Lý Thường Kiệt\nHoàn Kiếm, Hà Nội");
        assertThat(listed.getIssuer().getName()).isEqualTo("Ánh Dương Studio");
        assertThat(listed.getCurrency()).isEqualTo("$");

        JsonNode portal = portalJson(f, id);
        assertThat(portal.path("title").asString()).isEqualTo("HOÁ ĐƠN THÁNG 9");
        assertThat(portal.path("dueDateLabel").asString()).isEqualTo("Hạn thanh toán");
        assertThat(portal.path("paymentLink").asString()).isEqualTo("https://pay.example.com/legacy-1");
        assertThat(portal.path("billTo").path("name").asString()).isEqualTo("Công ty TNHH Bình Minh");
        assertThat(portal.path("billTo").path("address").asString()).isEqualTo("12 Lý Thường Kiệt\nHoàn Kiếm, Hà Nội");
        assertThat(portal.path("issuer").path("name").asString()).isEqualTo("Ánh Dương Studio");
        // Whitelisted: neither the legacy keys, the conversion marker nor the internal billing fields reach the client.
        assertThat(portal.toString()).doesNotContain("legacyConversion").doesNotContain("clientName")
                .doesNotContain("customTitle").doesNotContain("internal only").doesNotContain("profileName");

        for (String text : java.util.List.of(portalPdf(f, id), adminPdf(f, id))) {
            assertThat(text).as(text).contains("Ánh Dương Studio", "HOÁ ĐƠN THÁNG 9", "BILL TO", "Công ty TNHH Bình Minh",
                    "12 Lý Thường Kiệt", "Hoàn Kiếm, Hà Nội", "HẠN THANH TOÁN", "Dựng phim — bản cuối", "$45.00",
                    "Total Due", "PAYMENT INFORMATION", "Pay online: https://pay.example.com/legacy-1")
                    // the V79 default it replaced, and the PDF's own defaults
                    .doesNotContain(f.agency()).doesNotContain("DUE DATE").doesNotContain("internal only");
        }
    }

    @Test
    void aLegacyInvoiceWithoutTheseKeys_looksExactlyAsBefore() throws Exception {
        Fixture f = fixture();
        String none = legacyInvoice(f, "SENT", null);
        String empty = legacyInvoice(f, "PAID", "{}");
        jdbc.execute(new ClassPathResource("db/migration/V79__payment_idempotency_key_and_invoice_issuer_snapshot.sql")
                .getContentAsString(StandardCharsets.UTF_8));
        String rowsBefore = jdbc.queryForObject("SELECT string_agg(to_jsonb(i)::text, '|' ORDER BY id) FROM \"Invoice\" i "
                + "WHERE id IN (?, ?)", String.class, none, empty);
        String pdfNone = portalPdf(f, none);
        String pdfEmpty = portalPdf(f, empty);
        String jsonNone = portalJson(f, none).toString();
        String jsonEmpty = portalJson(f, empty).toString();

        convert();

        assertThat(jdbc.queryForObject("SELECT string_agg(to_jsonb(i)::text, '|' ORDER BY id) FROM \"Invoice\" i "
                + "WHERE id IN (?, ?)", String.class, none, empty)).isEqualTo(rowsBefore);
        assertThat(portalPdf(f, none)).isEqualTo(pdfNone);
        assertThat(portalPdf(f, empty)).isEqualTo(pdfEmpty);
        assertThat(portalJson(f, none).toString()).isEqualTo(jsonNone);
        assertThat(portalJson(f, empty).toString()).isEqualTo(jsonEmpty);
        // As before V100: the agency's name (V79), the default title and due label, no BILL TO details.
        assertThat(pdfNone).contains(f.agency(), "INVOICE", "DUE DATE", "BILL TO").doesNotContain("Công ty");
        assertThat(listed(f, none).getBillTo()).isNull();
        assertThat(listed(f, none).getTitle()).isNull();
    }

    @Test
    void aConvertedVoidInvoice_keepsItsPresentation_andStillAsksForNothing() throws Exception {
        Fixture f = fixture();
        String id = legacyInvoice(f, "VOID", PRESENTATION);

        convert();

        assertThat(jdbc.queryForObject("SELECT status::text FROM \"Invoice\" WHERE id = ?", String.class, id)).isEqualTo("VOID");
        for (String text : java.util.List.of(portalPdf(f, id), adminPdf(f, id))) {
            assertThat(text).as(text).contains("HOÁ ĐƠN THÁNG 9", "VOID", "Voided — nothing is due", "Công ty TNHH Bình Minh",
                            "Ánh Dương Studio")
                    .doesNotContain("PAYMENT INFORMATION").doesNotContain("Pay online").doesNotContain("0011223344")
                    .doesNotContain("Total Due");
        }
        JsonNode portal = portalJson(f, id);
        assertThat(portal.path("status").asString()).isEqualTo("VOID");
        assertThat(portal.path("title").asString()).isEqualTo("HOÁ ĐƠN THÁNG 9");
    }
}
