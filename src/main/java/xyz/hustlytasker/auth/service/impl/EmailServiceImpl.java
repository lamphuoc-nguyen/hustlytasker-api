package xyz.hustlytasker.auth.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import xyz.hustlytasker.auth.service.EmailDeliveryException;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.MailBrand;

import java.util.List;
import java.util.Map;

/**
 * Bản thật, gọi REST API của Resend. Đặt {@code app.email.mock=true} để chạy bằng
 * {@link NoOpEmailServiceImpl} (mặc định ở profile local/test).
 *
 * <p><b>Thất bại KHÔNG còn im lặng.</b> Trước 2026-08-26, {@code send()} bắt mọi {@code Exception}
 * rồi chỉ {@code log.error(e.getMessage())} — Resend từ chối (domain chưa verify, key sai, 429) thì
 * signup vẫn báo thành công và không ai biết email không tới, vì message của exception không nói rõ
 * lý do. Nay: thử lại các lỗi tạm thời, log kèm HTTP status + body lỗi thật của Resend, và ném
 * {@link EmailDeliveryException} khi hết lượt. Exception đó không tới được thread request (mọi
 * method ở đây đều {@code @Async}) mà kết thúc ở {@code AsyncConfig}, nên hợp đồng của các endpoint
 * không đổi — chỉ có log là nói thật.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "app.email.mock", havingValue = "false", matchIfMissing = true)
public class EmailServiceImpl implements EmailService {

    /** Resend giới hạn 2 request/giây; một lần giao task cho nhiều người là đủ chạm 429. */
    private static final int MAX_ATTEMPTS = 3;
    private static final long RETRY_BASE_DELAY_MS = 500L;
    private static final int MAX_LOGGED_BODY_CHARS = 500;

    /**
     * Gắn vào mọi email dưới dạng tag {@code source} để phân biệt trên dashboard Resend.
     *
     * <p>Hệ Next.js cũ vẫn đang chạy và dùng CHUNG một API key với API này (xem HISTORY_WORK_LOG §12.5),
     * nên nhìn vào log Resend không thể biết email nào do bên nào gửi. Tag này trả lời được câu đó
     * mà không phải đổi gì ở hệ cũ. Giá trị tag chỉ được chứa chữ/số/gạch dưới/gạch ngang.
     */
    private static final String SOURCE_TAG = "spring-api";

    private final RestClient restClient;
    private final String fromAddress;
    /** OC F1 (BG6): địa chỉ gửi trần — thư white-label chỉ đổi TÊN hiển thị đứng trước nó. */
    private final String fromEmail;
    /** Chỉ để câu chữ trong email PIN khớp với hạn thật — nguồn sự thật là {@code ReviewProperties.Share}. */
    private final int pinTtlMinutes;
    /** N110: gốc của link trong thư gửi thành viên. Rỗng thì thư không có link. */
    private final String webBaseUrl;

    public EmailServiceImpl(
            @Value("${resend.api-key}") String apiKey,
            @Value("${resend.from-email}") String fromEmail,
            @Value("${resend.sender-name}") String senderName,
            @Value("${app.review.share.pin-ttl-minutes:10}") int pinTtlMinutes,
            // OC F1: cấu hình được chỉ để test bắt đúng JSON gửi đi (HttpServer của JDK); prod không đặt ⇒ Resend thật.
            @Value("${resend.base-url:https://api.resend.com}") String baseUrl,
            @Value("${app.notification.web-base-url:}") String webBaseUrl
    ) {
        this.pinTtlMinutes = pinTtlMinutes;
        this.webBaseUrl = webBaseUrl == null ? "" : webBaseUrl.replaceAll("/+$", "");
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .build();
        this.fromAddress = senderName + " <" + fromEmail + ">";
        this.fromEmail = fromEmail;
    }

    @Async
    @Override
    public void sendOtpEmail(String toEmail, String otpCode) {
        String subject = "Your password reset code - HustlyTasker";
        String html = "<p>Your password reset code is: <b>" + escape(otpCode) + "</b>. "
                + "It is valid for 10 minutes.</p>";
        send(toEmail, subject, html, "OTP"); // KHÔNG log otpCode (D8)
    }

    @Async
    @Override
    public void sendVerificationEmail(String toEmail, String verificationUrl) {
        String subject = "Verify your account - HustlyTasker";
        String html = "<p>Click the link below to verify your account: "
                + "<a href=\"" + escape(verificationUrl) + "\">Verify now</a></p>";
        send(toEmail, subject, html, "VERIFICATION"); // KHÔNG log raw token/URL chứa token
    }

    @Async
    @Override
    public void sendPasswordChangedNotification(String toEmail) {
        String subject = "Security alert: your password was changed - HustlyTasker";
        String html = "<p>Your account password was just changed. "
                + "If you did not make this change, contact support@hustlytasker.com right away.</p>";
        send(toEmail, subject, html, "PASSWORD_CHANGED");
    }

    @Async
    @Override
    public void sendWorkspaceInvitationEmail(String toEmail, String workspaceName, String inviterUsername, String message) {
        String subject = inviterUsername + " invited you to join " + workspaceName + " - HustlyTasker";
        StringBuilder html = new StringBuilder()
                .append("<p><b>").append(escape(inviterUsername)).append("</b> invited you to join the folder <b>")
                .append(escape(workspaceName)).append("</b>.</p>");
        if (message != null && !message.isBlank()) {
            html.append("<p>Message: ").append(escape(message)).append("</p>");
        }
        html.append(actionLink("/dashboard/invitations", "View invitation"));
        send(toEmail, subject, html.toString(), "WORKSPACE_INVITATION");
    }

    @Async
    @Override
    public void sendAgencyInvitationEmail(String toEmail, String agencyName, String inviterUsername, String message) {
        String subject = inviterUsername + " invited you to join " + agencyName + " - HustlyTasker";
        StringBuilder html = new StringBuilder()
                .append("<p><b>").append(escape(inviterUsername)).append("</b> invited you to join the agency <b>")
                .append(escape(agencyName)).append("</b>. You'll see the tasks assigned to you.</p>");
        if (message != null && !message.isBlank()) {
            html.append("<p>Message: ").append(escape(message)).append("</p>");
        }
        html.append(actionLink("/dashboard/invitations", "View invitation"));
        send(toEmail, subject, html.toString(), "AGENCY_INVITATION");
    }

    @Async
    @Override
    public void sendAgencyInvitationRespondedEmail(String toEmail, String agencyName, String targetUsername, boolean accepted) {
        String action = accepted ? "accepted" : "declined";
        String subject = targetUsername + " " + action + " the invitation to join " + agencyName + " - HustlyTasker";
        String html = "<p><b>" + escape(targetUsername) + "</b> " + action + " the invitation to join the agency <b>" + escape(agencyName) + "</b>.</p>";
        send(toEmail, subject, html, "AGENCY_INVITATION_RESPONSE");
    }

    @Async
    @Override
    public void sendWorkspaceInvitationRespondedEmail(String toEmail, String workspaceName, String targetUsername, boolean accepted) {
        String action = accepted ? "accepted" : "declined";
        String subject = targetUsername + " " + action + " the invitation to join " + workspaceName + " - HustlyTasker";
        String html = "<p><b>" + escape(targetUsername) + "</b> " + action + " the invitation to join the folder <b>" + escape(workspaceName) + "</b>.</p>";
        send(toEmail, subject, html, "WORKSPACE_INVITATION_RESPONSE");
    }

    @Async
    @Override
    public void sendTaskAssignedEmail(String toEmail, String taskTitle, String workspaceName) {
        // English like the in-app notice of the same event (spec v2 §11, owner rule 2026-10-04 — W7).
        String subject = "New task assigned to you in " + workspaceName + " - HustlyTasker";
        String html = "<p>You were assigned <b>" + escape(taskTitle) + "</b> in <b>" + escape(workspaceName) + "</b>.</p>"
                + actionLink("/dashboard/tasks", "Open your tasks");
        send(toEmail, subject, html, "TASK_ASSIGNED");
    }

    @Async
    @Override
    public void sendTaskCompletedEmail(String toEmail, String taskTitle, String workspaceName, java.math.BigDecimal wageVND) {
        String subject = "Task completed and approved - HustlyTasker";
        String html = "<p>The task <b>" + escape(taskTitle) + "</b> in <b>" + escape(workspaceName) + "</b> was completed and approved.</p>"
                + "<p>Wage recognised for this task: <b>" + (wageVND != null ? String.format(java.util.Locale.US, "%,.0f", wageVND) : "0") + " VND</b>.</p>";
        send(toEmail, subject, html, "TASK_COMPLETED");
    }

    // Client mails (a guest on /r/, a portal client) are English only — owner rule 2026-10-04, spec §12.
    @Async
    @Override
    public void sendGuestSubscriptionPin(String toEmail, String pin, String shareName, MailBrand brand) {
        String subject = "Your verification code" + subjectSuffix(brand);
        String html = "<p>You just left feedback on <b>" + escape(shareName) + "</b>.</p>"
                + "<p>Enter this code to get an email when there's a new version: <b>" + escape(pin) + "</b>. "
                + "The code is valid for " + pinTtlMinutes + " minutes.</p>"
                + "<p>Don't want updates? Just ignore this email: without the code we won't email you about new "
                + "versions.</p>";
        send(toEmail, subject, html, "GUEST_SUBSCRIPTION_PIN", fromFor(brand)); // KHÔNG log pin (D8)
    }

    @Async
    @Override
    public void sendPortalNotifyPin(String toEmail, String pin, String clientDisplayName, MailBrand brand) {
        String subject = "Your verification code" + subjectSuffix(brand);
        String html = "<p>You asked to get email updates for <b>" + escape(clientDisplayName) + "</b>.</p>"
                + "<p>Enter this code to verify your email: <b>" + escape(pin) + "</b>. "
                + "The code is valid for " + pinTtlMinutes + " minutes.</p>"
                + "<p>If you didn't ask for this code, just ignore this email: we won't send you anything else.</p>";
        send(toEmail, subject, html, "PORTAL_NOTIFY_PIN", fromFor(brand)); // KHÔNG log pin, cùng lý do D8 của F08.
    }

    @Async
    @Override
    public void sendNotificationEmail(String toEmail, String title, String body, String unsubscribeUrl) {
        String subject = title + " - HustlyTasker";
        String html = "<p><b>" + escape(title) + "</b></p>"
                + "<p>" + escape(body) + "</p>"
                + actionLink("/dashboard/tasks", "Open HustlyTasker")
                + unsubscribeFooter(unsubscribeUrl);
        send(toEmail, subject, html, "NOTIFICATION");
    }

    @Async
    @Override
    public void sendNotificationDigestEmail(String toEmail, String digestMode, List<String> lines,
                                            String unsubscribeUrl) {
        boolean daily = "DAILY".equals(digestMode);
        // English around the English notices it carries (spec v2 §11, owner rule 2026-10-04 — W7).
        String subject = (daily ? "Your notifications today" : "New notifications")
                + " (" + lines.size() + ") - HustlyTasker";
        StringBuilder html = new StringBuilder()
                .append("<p>You have <b>").append(lines.size()).append("</b> new ")
                .append(lines.size() == 1 ? "notification" : "notifications")
                .append(daily ? " in the last 24 hours" : " in the last hour").append(":</p><ul>");
        for (String line : lines) {
            html.append("<li>").append(escape(line)).append("</li>");
        }
        html.append("</ul>").append(actionLink("/dashboard/tasks", "Open HustlyTasker")).append(unsubscribeFooter(unsubscribeUrl));
        send(toEmail, subject, html.toString(), "NOTIFICATION_DIGEST");
    }

    @Async
    @Override
    public void sendInvoiceCreatedEmail(String toEmail, String invoiceNumber, java.math.BigDecimal totalDue,
                                        String currency, MailBrand brand) {
        String subject = "New invoice #" + invoiceNumber + subjectSuffix(brand);
        String amount = totalDue == null ? "" : String.format(java.util.Locale.US, "%,.2f", totalDue);
        // D-OC-4 (mọi chế độ): khách phải biết AI phát hành — trước OC F1 thư không có tên agency nào, nên "chúng tôi"
        // đọc thành HustlyTasker.
        String agency = brand != null && brand.hasAgencyName() ? escape(oneLine(brand.agencyName())) : null;
        String html = (agency == null
                ? "<p>A new invoice was issued: <b>#" + escape(invoiceNumber) + "</b>.</p>"
                : "<p><b>" + agency + "</b> issued a new invoice: <b>#" + escape(invoiceNumber) + "</b>.</p>")
                + "<p>Total: <b>" + (currency == null ? "" : escape(currency) + " ") + amount + "</b>.</p>"
                + "<p>Please contact " + (agency == null ? "us" : agency)
                + " if you need more details or a PDF copy of the invoice.</p>";
        send(toEmail, subject, html, "INVOICE_CREATED", fromFor(brand));
    }

    @Async
    @Override
    public void sendProjectGuestInvitationEmail(String toEmail, String projectName, String roleLabel,
                                                String portalUrl, java.time.LocalDateTime expiresAt, MailBrand brand) {
        String agencyName = brand != null && brand.hasAgencyName() ? oneLine(brand.agencyName()) : "An agency";
        String subject = agencyName + " shared \"" + projectName + "\" with you";
        String expiry = expiresAt == null ? "This link doesn't expire."
                : "This link works until " + expiresAt.toLocalDate() + ".";
        String html = "<p><b>" + escape(agencyName) + "</b> invited you to the project <b>" + escape(projectName)
                + "</b> as <b>" + escape(roleLabel) + "</b>.</p>"
                + "<p><a href=\"" + escape(portalUrl) + "\">Open the project</a></p>"
                + "<p style=\"font-size:12px;color:#666\">" + expiry
                + " The link is personal to you — don't forward it.</p>";
        send(toEmail, subject, html, "PROJECT_GUEST_INVITATION", fromFor(brand));
    }

    /** W5-C — see the interface: synchronous so the client channel layer can record SENT / FAILED. */
    @Override
    public void sendClientMessageEmail(String toEmail, String subject, List<String> paragraphs, String actionLabel,
                                       String actionUrl, String footnote, String unsubscribeUrl, MailBrand brand) {
        StringBuilder html = new StringBuilder();
        for (String paragraph : paragraphs == null ? List.<String>of() : paragraphs) {
            html.append("<p>").append(escape(paragraph)).append("</p>");
        }
        if (actionUrl != null && !actionUrl.isBlank()) {
            html.append("<p><a href=\"").append(escape(actionUrl)).append("\">")
                    .append(escape(actionLabel == null || actionLabel.isBlank() ? "Open" : actionLabel))
                    .append("</a></p>");
        }
        if (footnote != null && !footnote.isBlank()) {
            html.append("<p style=\"font-size:12px;color:#666\">").append(escape(footnote)).append("</p>");
        }
        html.append("<hr><p style=\"font-size:12px;color:#666\">You receive these emails because a team you work with "
                        + "added this address for project updates. <a href=\"")
                .append(escape(unsubscribeUrl)).append("\">Unsubscribe</a></p>");
        // oneLine: the subject carries a task title the agency typed — no line break may reach the Subject header.
        send(toEmail, oneLine(subject == null ? "" : subject), html.toString(), "CLIENT_MESSAGE", fromFor(brand));
    }

    // ============================================================ OC F1 (BG6) — thư tới khách/guest mang tên agency

    /**
     * D-OC-3: tên hiển thị tối đa — đủ cho tên agency thật, đủ ngắn để không ai dựng được một "câu" lừa đảo dài ở ô
     * người gửi. Đếm theo code point (tên tiếng Việt).
     */
    private static final int MAX_SENDER_NAME_CODE_POINTS = 64;

    /** 45 byte UTF-8 → 60 ký tự base64 → encoded-word 72 ký tự, dưới trần 75 của RFC 2047 §2. */
    private static final int ENCODED_WORD_MAX_BYTES = 45;

    /**
     * Ký tự bị thay bằng khoảng trắng trong tên agency trước khi vào header {@code From}: ký tự điều khiển/định dạng/
     * ngắt dòng (CR/LF = chèn header; ký tự định dạng = đảo chiều chữ, zero-width) và {@code " \ < > @} — những ký tự
     * làm một bộ phân tích địa chỉ đọc ra một địa chỉ thứ hai hoặc thoát khỏi chuỗi trong ngoặc kép.
     */
    private static final java.util.regex.Pattern UNSAFE_IN_SENDER_NAME =
            java.util.regex.Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\"\\\\<>@]");

    private static final java.util.regex.Pattern LINE_BREAKING = java.util.regex.Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]");

    /**
     * Người gửi của một thư tới khách: {@code "Tên agency" <địa chỉ toàn cục>} khi gói cho white-label và tên dùng được
     * (D-OC-3); còn lại là người gửi toàn cục y như mọi thư khác. Địa chỉ không bao giờ đổi — domain gửi thuộc N60.
     */
    private String fromFor(MailBrand brand) {
        String name = brand != null && brand.whiteLabel() ? senderDisplayName(brand.agencyName()) : null;
        return name == null ? fromAddress : name + " <" + fromEmail + ">";
    }

    /** Tên đã lọc, sẵn sàng đặt trước {@code <địa chỉ>}; {@code null} khi lọc xong không còn gì. */
    static String senderDisplayName(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = UNSAFE_IN_SENDER_NAME.matcher(raw).replaceAll(" ").replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_SENDER_NAME_CODE_POINTS) {
            cleaned = cleaned.substring(0, cleaned.offsetByCodePoints(0, MAX_SENDER_NAME_CODE_POINTS)).trim();
        }
        boolean ascii = cleaned.chars().allMatch(c -> c < 0x80);
        // ASCII ⇒ chuỗi trong ngoặc kép (dấu phẩy, dấu chấm, dấu hai chấm hợp lệ); ngoài ASCII ⇒ encoded-word RFC 2047
        // (không để trong ngoặc kép), không phụ thuộc Resend có tự mã hoá hay không.
        return ascii ? "\"" + cleaned + "\"" : encodedWords(cleaned);
    }

    /** RFC 2047 "B": cắt theo code point để không encoded-word nào quá 75 ký tự hay xẻ đôi một ký tự nhiều byte. */
    private static String encodedWords(String text) {
        StringBuilder out = new StringBuilder();
        StringBuilder chunk = new StringBuilder();
        int chunkBytes = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int bytes = ch.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (chunkBytes + bytes > ENCODED_WORD_MAX_BYTES && chunk.length() > 0) {
                appendEncodedWord(out, chunk.toString());
                chunk.setLength(0);
                chunkBytes = 0;
            }
            chunk.append(ch);
            chunkBytes += bytes;
            i += Character.charCount(cp);
        }
        appendEncodedWord(out, chunk.toString());
        return out.toString();
    }

    private static void appendEncodedWord(StringBuilder out, String chunk) {
        if (!out.isEmpty()) {
            out.append(' ');
        }
        out.append("=?UTF-8?B?")
                .append(java.util.Base64.getEncoder().encodeToString(chunk.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .append("?=");
    }

    /** Đuôi tiêu đề thư tới khách: {@code " - {agency}"} khi white-label, {@code " - HustlyTasker"} như cũ khi không. */
    private static String subjectSuffix(MailBrand brand) {
        if (brand != null && brand.whiteLabel()) {
            return brand.hasAgencyName() ? " - " + oneLine(brand.agencyName()) : "";
        }
        return " - HustlyTasker";
    }

    /** Tên agency trong tiêu đề/thân thư — không bao giờ mang ngắt dòng vào header {@code Subject}. */
    private static String oneLine(String raw) {
        return LINE_BREAKING.matcher(raw).replaceAll(" ").replaceAll("\\s+", " ").trim();
    }

    /**
     * F12 — chân thư huỷ nhận, dùng chung cho cả thư tức thì lẫn thư digest.
     *
     * <p>Cùng khuôn với {@link #sendClientMessageEmail} (trước W5: thư "có bản mới" của F08), và cùng lý do nó là bắt buộc ở đó:
     * một lá thư định kỳ mà không có đường huỷ thì đường duy nhất còn lại cho người nhận là nút báo
     * spam — thứ làm hỏng danh tiếng gửi thư của cả domain, không riêng lá thư đó.
     */
    private static String unsubscribeFooter(String unsubscribeUrl) {
        if (unsubscribeUrl == null || unsubscribeUrl.isBlank()) {
            return "";
        }
        return "<hr><p style=\"font-size:12px;color:#666\">"
                + "<a href=\"" + escape(unsubscribeUrl) + "\">Unsubscribe from notification emails</a></p>";
    }

    /** N110: nút mở web trong thư gửi thành viên. */
    private String actionLink(String path, String label) {
        if (webBaseUrl.isBlank()) {
            return "";
        }
        return "<p><a href=\"" + escape(webBaseUrl + path) + "\">" + escape(label) + "</a></p>";
    }

    /**
     * Thoát ký tự HTML cho MỌI giá trị do người dùng nhập được nhúng vào thân email.
     *
     * <p>Thêm 2026-08-26 cùng F08 D5, và cố ý áp cho cả các email cũ chứ không riêng hai cái mới:
     * {@code sendWorkspaceInvitationEmail} nhúng thẳng {@code message} — một chuỗi do người mời gõ —
     * vào HTML, và tên task/workspace/username cũng đều là chữ người dùng đặt. Email client hiếm khi
     * chạy script, nhưng thẻ HTML thô vẫn đủ để dựng một nút bấm giả trong một email thật gửi từ
     * domain thật của chúng ta. Thoát chuỗi không đổi gì với nội dung hợp lệ.
     */
    private static String escape(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private void send(String toEmail, String subject, String html, String type) {
        send(toEmail, subject, html, type, fromAddress);
    }

    /** OC F1: {@code from} theo từng thư — chỉ 5 thư tới khách/guest truyền khác {@link #fromAddress}. */
    private void send(String toEmail, String subject, String html, String type, String from) {
        // Chỉ log loại email + người nhận, KHÔNG log nội dung (OTP, token, link chứa token).
        log.info("[EMAIL {}] Sending to: {}", type, toEmail);

        Map<String, Object> body = Map.of(
                "from", from,
                "to", List.of(toEmail),
                "subject", subject,
                "html", html,
                "tags", List.of(
                        Map.of("name", "source", "value", SOURCE_TAG),
                        Map.of("name", "type", "value", type)));

        for (int attempt = 1; ; attempt++) {
            try {
                Map<?, ?> response = restClient.post()
                        .uri("/emails")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .body(Map.class);
                // Log id của Resend để tra ngược được một email cụ thể trên dashboard khi user báo
                // "không nhận được" — trước đây không có gì nối log của ta với log của Resend.
                log.info("[EMAIL {}] Đã gửi tới {} (resendId={}, attempt={})",
                        type, toEmail, response != null ? response.get("id") : null, attempt);
                return;

            } catch (RestClientResponseException e) {
                // Body lỗi của Resend mới là thứ nói lý do thật ("domain is not verified",
                // "invalid api key", "rate limit exceeded"); e.getMessage() chỉ có status.
                String detail = e.getStatusCode().value() + " " + truncate(e.getResponseBodyAsString());
                if (!isRetryable(e.getStatusCode().value()) || attempt >= MAX_ATTEMPTS) {
                    throw fail(type, toEmail, attempt, detail, e);
                }
                log.warn("[EMAIL {}] Gửi tới {} lỗi tạm thời ({}), thử lại lần {}/{}",
                        type, toEmail, detail, attempt + 1, MAX_ATTEMPTS);
                sleepBeforeRetry(attempt, e);

            } catch (ResourceAccessException e) {
                // Timeout/DNS/connection reset — không có response, luôn đáng thử lại.
                if (attempt >= MAX_ATTEMPTS) {
                    throw fail(type, toEmail, attempt, "không kết nối được Resend: " + e.getMessage(), e);
                }
                log.warn("[EMAIL {}] Gửi tới {} không kết nối được ({}), thử lại lần {}/{}",
                        type, toEmail, e.getMessage(), attempt + 1, MAX_ATTEMPTS);
                sleepBeforeRetry(attempt, null);
            }
        }
    }

    /** 429 (chạm giới hạn 2 req/s) và 5xx là lỗi tạm thời; 4xx còn lại là cấu hình sai, thử lại vô ích. */
    private static boolean isRetryable(int status) {
        return status == 429 || status >= 500;
    }

    private static EmailDeliveryException fail(String type, String toEmail, int attempts, String detail, Exception cause) {
        // Message này đi thẳng vào log qua AsyncConfig — chỉ chứa loại email, người nhận và lỗi của
        // Resend, KHÔNG chứa subject/html (D8).
        return new EmailDeliveryException(
                "Gửi email " + type + " tới " + toEmail + " thất bại sau " + attempts + " lần thử: " + detail,
                cause);
    }

    private static void sleepBeforeRetry(int attempt, RestClientResponseException e) {
        long delayMs = RETRY_BASE_DELAY_MS * attempt;
        // Resend trả Retry-After khi 429 — tôn trọng nó thay vì đoán, nhưng chặn trên 5s để một
        // header bất thường không giữ thread của pool async quá lâu.
        if (e != null && e.getResponseHeaders() != null) {
            String retryAfter = e.getResponseHeaders().getFirst("retry-after");
            if (retryAfter != null) {
                try {
                    delayMs = Math.min(Long.parseLong(retryAfter.trim()) * 1000L, 5000L);
                } catch (NumberFormatException ignored) {
                    // Header dạng HTTP-date thay vì số giây — cứ dùng backoff mặc định.
                }
            }
        }
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new EmailDeliveryException("Bị ngắt trong lúc chờ thử gửi lại email", interrupted);
        }
    }

    private static String truncate(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return "(không có body)";
        }
        return responseBody.length() <= MAX_LOGGED_BODY_CHARS
                ? responseBody
                : responseBody.substring(0, MAX_LOGGED_BODY_CHARS) + "…(cắt bớt)";
    }
}