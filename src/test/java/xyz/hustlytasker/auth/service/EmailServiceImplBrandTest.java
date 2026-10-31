package xyz.hustlytasker.auth.service;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.service.impl.EmailServiceImpl;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OC F1 (BG6, Q-OC-20 = a) — thư gửi KHÁCH/guest mang tên agency thay cho HustlyTasker khi gói cho white-label.
 *
 * <p>Bắt đúng JSON {@code EmailServiceImpl} gửi tới Resend bằng một {@link HttpServer} của JDK (cấu hình
 * {@code resend.base-url}) — không mock chính lớp đang kiểm, nên {@code from}/{@code subject}/{@code html} ở đây là thứ
 * Resend thật sẽ nhận. Gọi impl trực tiếp (không qua Spring) ⇒ {@code @Async} không áp dụng, mỗi lần gửi là đồng bộ.
 */
class EmailServiceImplBrandTest {

    private static final String FROM_EMAIL = "notification@hustlytasker.xyz";
    private static final String PRODUCT_FROM = "HustlyTasker <" + FROM_EMAIL + ">";
    private static final String AGENCY = "Blue Fox Studio";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<Map<String, Object>> sent = new CopyOnWriteArrayList<>();
    private HttpServer resend;
    private EmailService emailService;

    @BeforeEach
    void startFakeResend() throws IOException {
        resend = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        resend.createContext("/emails", exchange -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> body = objectMapper.readValue(exchange.getRequestBody().readAllBytes(), Map.class);
            sent.add(body);
            byte[] response = "{\"id\":\"fake-resend-id\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(response);
            }
        });
        resend.start();
        emailService = new EmailServiceImpl("re_test_key", FROM_EMAIL, "HustlyTasker", 10,
                "http://127.0.0.1:" + resend.getAddress().getPort(), "https://app.example.com/");
    }

    @AfterEach
    void stopFakeResend() {
        resend.stop(0);
    }

    /**
     * Gửi đủ 4 thư tới khách/guest với cùng một brand, trả 4 body theo đúng thứ tự gửi. (W5: thư "có bản mới" đã thành
     * client message — {@code sendClientMessageEmail}, có test riêng.)
     */
    private List<Map<String, Object>> sendAllClientMails(MailBrand brand) {
        emailService.sendGuestSubscriptionPin("guest@example.com", "123456", "Bản dựng tháng 9", brand);
        emailService.sendPortalNotifyPin("client@example.com", "654321", "Khách A", brand);
        emailService.sendInvoiceCreatedEmail("client@example.com", "INV-1", BigDecimal.TEN, "USD", brand);
        emailService.sendProjectGuestInvitationEmail("guest@example.com", "Dự án B", "Reviewer",
                "https://x/share/token", LocalDateTime.of(2026, 10, 1, 0, 0), brand);
        assertThat(sent).hasSize(4);
        return List.copyOf(sent);
    }

    private static String from(Map<String, Object> body) {
        return (String) body.get("from");
    }

    private static String subject(Map<String, Object> body) {
        return (String) body.get("subject");
    }

    private static String html(Map<String, Object> body) {
        return (String) body.get("html");
    }

    @Test
    void whiteLabelClientMailsNameTheAgencyAndNeverHustlyTasker() {
        for (Map<String, Object> body : sendAllClientMails(new MailBrand(AGENCY, true))) {
            assertThat(from(body)).isEqualTo("\"" + AGENCY + "\" <" + FROM_EMAIL + ">");
            assertThat(subject(body)).doesNotContainIgnoringCase("hustly").contains(AGENCY);
            assertThat(html(body)).doesNotContainIgnoringCase("hustly");
        }
    }

    @Test
    void whiteLabelSubjectsSwapTheProductSuffixForTheAgency() {
        List<Map<String, Object>> bodies = sendAllClientMails(new MailBrand(AGENCY, true));
        // W5 review fix: the guest and portal PIN mails are English client copy (owner rule 2026-10-04).
        assertThat(subject(bodies.get(0))).isEqualTo("Your verification code - " + AGENCY);
        assertThat(subject(bodies.get(1))).isEqualTo("Your verification code - " + AGENCY);
        assertThat(subject(bodies.get(2))).isEqualTo("New invoice #INV-1 - " + AGENCY);
        assertThat(subject(bodies.get(3))).isEqualTo(AGENCY + " shared \"Dự án B\" with you");
    }

    /** Ca canh: gói không white-label ⇒ người gửi + tiêu đề nguyên văn hôm nay (xanh trước và sau khi vá). */
    @Test
    void withoutWhiteLabelTheProductSenderAndSubjectsStay() {
        List<Map<String, Object>> bodies = sendAllClientMails(new MailBrand(AGENCY, false));
        bodies.forEach(body -> assertThat(from(body)).isEqualTo(PRODUCT_FROM));
        assertThat(subject(bodies.get(0))).isEqualTo("Your verification code - HustlyTasker");
        assertThat(subject(bodies.get(1))).isEqualTo("Your verification code - HustlyTasker");
        assertThat(subject(bodies.get(2))).isEqualTo("New invoice #INV-1 - HustlyTasker");
        assertThat(subject(bodies.get(3))).isEqualTo(AGENCY + " shared \"Dự án B\" with you");
    }

    /** W5 review fix (owner rule 2026-10-04, spec §12): the PIN mails a client reads carry no Vietnamese at all. */
    @Test
    void guestAndPortalPinMailsAreEnglishClientCopy() {
        List<Map<String, Object>> bodies = sendAllClientMails(new MailBrand(AGENCY, true));
        for (Map<String, Object> body : bodies.subList(0, 2)) {
            assertThat(html(body)).contains("The code is valid for 10 minutes.");
            assertThat(html(body)).doesNotContain("Mã").doesNotContain("Bạn").doesNotContain("phút");
        }
        assertThat(html(bodies.get(0))).contains("You just left feedback on <b>");
    }

    /** D-OC-4: thư hoá đơn tới khách phải nói AI phát hành — ở cả hai chế độ, không riêng white-label. */
    @Test
    void invoiceMailNamesTheIssuingAgencyInBothModes() {
        for (boolean whiteLabel : new boolean[]{true, false}) {
            sent.clear();
            emailService.sendInvoiceCreatedEmail("client@example.com", "INV-2", BigDecimal.ONE, "USD",
                    new MailBrand(AGENCY, whiteLabel));
            assertThat(html(sent.get(0))).as("whiteLabel=%s", whiteLabel).contains(AGENCY);
        }
    }

    /** D-OC-3: tên do agency tự đặt KHÔNG được chèn thêm header hay một địa chỉ thứ hai vào {@code from}. */
    @Test
    void agencyNameCannotInjectHeadersOrASecondAddress() {
        emailService.sendGuestSubscriptionPin("guest@example.com", "123456", "Link",
                new MailBrand("Evil\"<x@y.com>\r\nBcc: victim@example.com\\", true));
        String from = from(sent.get(0));
        assertThat(from).doesNotContain("\r").doesNotContain("\n").doesNotContain("\\")
                .endsWith(" <" + FROM_EMAIL + ">").contains("Evil");
        assertThat(from.chars().filter(c -> c == '<').count()).isEqualTo(1);
        assertThat(from.chars().filter(c -> c == '>').count()).isEqualTo(1);
        assertThat(from.chars().filter(c -> c == '@').count()).isEqualTo(1);
        assertThat(from.chars().filter(c -> c == '"').count()).isEqualTo(2);
    }

    /**
     * D-OC-3: ký tự mà bước gộp khoảng trắng ({@code \s}) KHÔNG bắt — NUL, ESC, ngắt dòng Unicode U+2028, đảo chiều chữ
     * U+202E — cũng bị loại khỏi tên người gửi. (Phá thử F1d: CR/LF bị chặn hai lần, nên test chỉ có CR/LF không thấy
     * lớp {@code \p{Cc}\p{Cf}\p{Zl}} biến mất.)
     */
    @Test
    void agencyNameLosesControlAndBidiCharactersThatWhitespaceDoesNotCatch() {
        String name = "Blue" + (char) 0x00 + "Fox" + (char) 0x1B + "[31m" + (char) 0x2028 + "Studio" + (char) 0x202E + "etats";
        emailService.sendGuestSubscriptionPin("guest@example.com", "123456", "Link", new MailBrand(name, true));
        assertThat(from(sent.get(0))).isEqualTo("\"Blue Fox [31m Studio etats\" <" + FROM_EMAIL + ">");
    }

    @Test
    void overlongAgencyNameIsCutTo64Characters() {
        emailService.sendGuestSubscriptionPin("guest@example.com", "123456", "Link",
                new MailBrand("A".repeat(100), true));
        assertThat(from(sent.get(0))).isEqualTo("\"" + "A".repeat(64) + "\" <" + FROM_EMAIL + ">");
    }

    @Test
    void blankAgencyNameFallsBackToTheProductSender() {
        emailService.sendGuestSubscriptionPin("guest@example.com", "123456", "Link", new MailBrand("  \r\n ", true));
        assertThat(from(sent.get(0))).isEqualTo(PRODUCT_FROM);
    }

    /** Tên tiếng Việt ⇒ encoded-word RFC 2047, mỗi từ ≤ 75 ký tự, giải mã ra đúng tên (không vỡ ký tự nhiều byte). */
    @Test
    void nonAsciiAgencyNameIsRfc2047EncodedInWordsOf75CharsAtMost() {
        String name = "Công ty Truyền thông Ánh Dương Việt Nam — Phòng Hậu kỳ Sáng tạo";
        emailService.sendGuestSubscriptionPin("guest@example.com", "123456", "Link", new MailBrand(name, true));
        String from = from(sent.get(0));
        assertThat(from).endsWith(" <" + FROM_EMAIL + ">");
        String display = from.substring(0, from.length() - (" <" + FROM_EMAIL + ">").length());
        assertThat(display).matches("^(=\\?UTF-8\\?B\\?[A-Za-z0-9+/=]+\\?=)( =\\?UTF-8\\?B\\?[A-Za-z0-9+/=]+\\?=)*$");
        StringBuilder decoded = new StringBuilder();
        Matcher word = Pattern.compile("=\\?UTF-8\\?B\\?([A-Za-z0-9+/=]+)\\?=").matcher(display);
        while (word.find()) {
            assertThat(word.group().length()).isLessThanOrEqualTo(75);
            decoded.append(new String(Base64.getDecoder().decode(word.group(1)), StandardCharsets.UTF_8));
        }
        assertThat(decoded.toString()).isEqualTo(name);
    }

    /** N110: mail to a member says where to go, and money reads as money. */
    @Test
    void memberMailLinksToTheWebAndFormatsMoney() {
        emailService.sendWorkspaceInvitationEmail("user@example.com", "Folder", "Minh", null);
        emailService.sendAgencyInvitationEmail("user@example.com", "Agency", "Minh", null);
        emailService.sendTaskAssignedEmail("user@example.com", "Task", "Folder");
        emailService.sendNotificationEmail("user@example.com", "Title", "Body", null);
        emailService.sendTaskCompletedEmail("user@example.com", "Task", "Folder", new java.math.BigDecimal("150000.00"));
        emailService.sendInvoiceCreatedEmail("client@example.com", "7", new java.math.BigDecimal("1500"), "USD", null);

        assertThat(html(sent.get(0))).contains("href=\"https://app.example.com/dashboard/invitations\"");
        assertThat(html(sent.get(1))).contains("href=\"https://app.example.com/dashboard/invitations\"");
        assertThat(html(sent.get(2))).contains("href=\"https://app.example.com/dashboard/tasks\"");
        assertThat(html(sent.get(3))).contains("href=\"https://app.example.com/dashboard/tasks\"");
        assertThat(html(sent.get(4))).contains("150,000 VND");
        assertThat(html(sent.get(5))).contains("USD 1,500.00");
    }

    /** Ca canh phạm vi Q-OC-20: thư hệ thống/nhân viên KHÔNG nhận brand, vẫn là HustlyTasker. */
    @Test
    void staffAndSystemMailKeepTheProductSender() {
        emailService.sendOtpEmail("user@example.com", "111111");
        emailService.sendTaskAssignedEmail("user@example.com", "Task", "Workspace");
        assertThat(sent).extracting(EmailServiceImplBrandTest::from).containsOnly(PRODUCT_FROM);
        assertThat(sent).extracting(EmailServiceImplBrandTest::subject).allMatch(s -> s.endsWith(" - HustlyTasker"));
    }
}
