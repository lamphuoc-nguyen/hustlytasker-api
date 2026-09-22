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
    /** Chỉ để câu chữ trong email PIN khớp với hạn thật — nguồn sự thật là {@code ReviewProperties.Share}. */
    private final int pinTtlMinutes;

    public EmailServiceImpl(
            @Value("${resend.api-key}") String apiKey,
            @Value("${resend.from-email}") String fromEmail,
            @Value("${resend.sender-name}") String senderName,
            @Value("${app.review.share.pin-ttl-minutes:10}") int pinTtlMinutes
    ) {
        this.pinTtlMinutes = pinTtlMinutes;
        this.restClient = RestClient.builder()
                .baseUrl("https://api.resend.com")
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .build();
        this.fromAddress = senderName + " <" + fromEmail + ">";
    }

    @Async
    @Override
    public void sendOtpEmail(String toEmail, String otpCode) {
        String subject = "Mã OTP khôi phục mật khẩu - HustlyTasker";
        String html = "<p>Mã OTP khôi phục mật khẩu của bạn là: <b>" + escape(otpCode) + "</b>. "
                + "Mã này có hiệu lực trong 10 phút.</p>";
        send(toEmail, subject, html, "OTP"); // KHÔNG log otpCode (D8)
    }

    @Async
    @Override
    public void sendVerificationEmail(String toEmail, String verificationUrl) {
        String subject = "Xác thực tài khoản - HustlyTasker";
        String html = "<p>Vui lòng nhấp vào liên kết sau để xác thực tài khoản của bạn: "
                + "<a href=\"" + escape(verificationUrl) + "\">Xác thực ngay</a></p>";
        send(toEmail, subject, html, "VERIFICATION"); // KHÔNG log raw token/URL chứa token
    }

    @Async
    @Override
    public void sendPasswordChangedNotification(String toEmail) {
        String subject = "Cảnh báo an toàn: Mật khẩu đã được thay đổi - HustlyTasker";
        String html = "<p>Mật khẩu tài khoản của bạn vừa được thay đổi thành công. "
                + "Nếu bạn không thực hiện thay đổi này, vui lòng liên hệ bộ phận hỗ trợ ngay lập tức.</p>";
        send(toEmail, subject, html, "PASSWORD_CHANGED");
    }

    @Async
    @Override
    public void sendWorkspaceInvitationEmail(String toEmail, String workspaceName, String inviterUsername, String message) {
        String subject = inviterUsername + " đã mời bạn tham gia " + workspaceName + " - HustlyTasker";
        StringBuilder html = new StringBuilder()
                .append("<p><b>").append(escape(inviterUsername)).append("</b> đã mời bạn tham gia workspace <b>")
                .append(escape(workspaceName)).append("</b>.</p>");
        if (message != null && !message.isBlank()) {
            html.append("<p>Lời nhắn: ").append(escape(message)).append("</p>");
        }
        send(toEmail, subject, html.toString(), "WORKSPACE_INVITATION");
    }

    @Async
    @Override
    public void sendWorkspaceInvitationRespondedEmail(String toEmail, String workspaceName, String targetUsername, boolean accepted) {
        String action = accepted ? "đã chấp nhận" : "đã từ chối";
        String subject = targetUsername + " " + action + " lời mời tham gia " + workspaceName + " - HustlyTasker";
        String html = "<p><b>" + escape(targetUsername) + "</b> " + action + " lời mời tham gia workspace <b>" + escape(workspaceName) + "</b>.</p>";
        send(toEmail, subject, html, "WORKSPACE_INVITATION_RESPONSE");
    }

    @Async
    @Override
    public void sendTaskAssignedEmail(String toEmail, String taskTitle, String workspaceName) {
        String subject = "Bạn đã được giao một task mới trong " + workspaceName + " - HustlyTasker";
        String html = "<p>Bạn đã được giao task mới có tiêu đề: <b>" + escape(taskTitle) + "</b> trong workspace <b>" + escape(workspaceName) + "</b>.</p>";
        send(toEmail, subject, html, "TASK_ASSIGNED");
    }

    @Async
    @Override
    public void sendTaskCompletedEmail(String toEmail, String taskTitle, String workspaceName, java.math.BigDecimal wageVND) {
        String subject = "Task đã hoàn tất và được duyệt - HustlyTasker";
        String html = "<p>Task <b>" + escape(taskTitle) + "</b> trong workspace <b>" + escape(workspaceName) + "</b> đã được hoàn tất và duyệt.</p>"
                + "<p>Số tiền công nhận được: <b>" + (wageVND != null ? wageVND.toPlainString() : "0") + " VND</b>.</p>";
        send(toEmail, subject, html, "TASK_COMPLETED");
    }

    @Async
    @Override
    public void sendGuestSubscriptionPin(String toEmail, String pin, String shareName) {
        String subject = "Mã xác minh email - HustlyTasker";
        String html = "<p>Bạn vừa gửi phản hồi trên link <b>" + escape(shareName) + "</b>.</p>"
                + "<p>Nhập mã sau để nhận email khi có bản mới: <b>" + escape(pin) + "</b>. "
                + "Mã có hiệu lực trong " + pinTtlMinutes + " phút.</p>"
                + "<p>Nếu bạn không muốn nhận thông báo, bỏ qua email này — chúng tôi sẽ không gửi gì thêm.</p>";
        send(toEmail, subject, html, "GUEST_SUBSCRIPTION_PIN"); // KHÔNG log pin (D8)
    }

    @Async
    @Override
    public void sendGuestAssetReadyEmail(String toEmail, String assetName, String reviewUrl, String unsubscribeUrl) {
        String subject = "Có bản mới để bạn xem - HustlyTasker";
        String html = "<p>Đã có bản mới của <b>" + escape(assetName) + "</b> để bạn xem và phản hồi.</p>"
                + "<p><a href=\"" + escape(reviewUrl) + "\">Xem ngay</a></p>"
                + "<hr><p style=\"font-size:12px;color:#666\">Bạn nhận email này vì đã xác minh địa chỉ "
                + "trên link chia sẻ. <a href=\"" + escape(unsubscribeUrl) + "\">Huỷ nhận thông báo</a>.</p>";
        send(toEmail, subject, html, "GUEST_ASSET_READY");
    }

    @Async
    @Override
    public void sendPortalNotifyPin(String toEmail, String pin, String clientDisplayName) {
        String subject = "Mã xác minh email - HustlyTasker";
        String html = "<p>Bạn vừa đăng ký nhận thông báo cho <b>" + escape(clientDisplayName) + "</b>.</p>"
                + "<p>Nhập mã sau để xác minh: <b>" + escape(pin) + "</b>. "
                + "Mã có hiệu lực trong " + pinTtlMinutes + " phút.</p>"
                + "<p>Nếu bạn không yêu cầu mã này, bỏ qua email — chúng tôi sẽ không gửi gì thêm.</p>";
        send(toEmail, subject, html, "PORTAL_NOTIFY_PIN"); // KHÔNG log pin, cùng lý do D8 của F08.
    }

    @Async
    @Override
    public void sendNotificationEmail(String toEmail, String title, String body, String unsubscribeUrl) {
        String subject = title + " - HustlyTasker";
        String html = "<p><b>" + escape(title) + "</b></p>"
                + "<p>" + escape(body) + "</p>"
                + unsubscribeFooter(unsubscribeUrl);
        send(toEmail, subject, html, "NOTIFICATION");
    }

    @Async
    @Override
    public void sendNotificationDigestEmail(String toEmail, String digestMode, List<String> lines,
                                            String unsubscribeUrl) {
        boolean daily = "DAILY".equals(digestMode);
        String subject = (daily ? "Tổng hợp thông báo trong ngày" : "Tổng hợp thông báo mới")
                + " (" + lines.size() + ") - HustlyTasker";
        StringBuilder html = new StringBuilder()
                .append("<p>Bạn có <b>").append(lines.size()).append("</b> thông báo mới ")
                .append(daily ? "trong 24 giờ qua" : "trong một giờ qua").append(":</p><ul>");
        for (String line : lines) {
            html.append("<li>").append(escape(line)).append("</li>");
        }
        html.append("</ul>").append(unsubscribeFooter(unsubscribeUrl));
        send(toEmail, subject, html.toString(), "NOTIFICATION_DIGEST");
    }

    @Async
    @Override
    public void sendInvoiceCreatedEmail(String toEmail, String invoiceNumber, java.math.BigDecimal totalDue,
                                        String currency) {
        String subject = "Hoá đơn mới #" + invoiceNumber + " - HustlyTasker";
        String amount = totalDue == null ? "" : totalDue.toPlainString();
        String html = "<p>Một hoá đơn mới đã được phát hành: <b>#" + escape(invoiceNumber) + "</b>.</p>"
                + "<p>Tổng tiền: <b>" + (currency == null ? "" : escape(currency)) + amount + "</b>.</p>"
                + "<p>Vui lòng liên hệ chúng tôi nếu cần thêm chi tiết hoặc bản PDF của hoá đơn.</p>";
        send(toEmail, subject, html, "INVOICE_CREATED");
    }

    @Async
    @Override
    public void sendProjectGuestInvitationEmail(String toEmail, String projectName, String agencyName, String roleLabel,
                                                String portalUrl, java.time.LocalDateTime expiresAt) {
        String subject = agencyName + " shared \"" + projectName + "\" with you";
        String expiry = expiresAt == null ? "This link doesn't expire."
                : "This link works until " + expiresAt.toLocalDate() + ".";
        String html = "<p><b>" + escape(agencyName) + "</b> invited you to the project <b>" + escape(projectName)
                + "</b> as <b>" + escape(roleLabel) + "</b>.</p>"
                + "<p><a href=\"" + escape(portalUrl) + "\">Open the project</a></p>"
                + "<p style=\"font-size:12px;color:#666\">" + expiry
                + " The link is personal to you — don't forward it.</p>";
        send(toEmail, subject, html, "PROJECT_GUEST_INVITATION");
    }

    /**
     * F12 — chân thư huỷ nhận, dùng chung cho cả thư tức thì lẫn thư digest.
     *
     * <p>Cùng khuôn với {@link #sendGuestAssetReadyEmail} của F08, và cùng lý do nó là bắt buộc ở đó:
     * một lá thư định kỳ mà không có đường huỷ thì đường duy nhất còn lại cho người nhận là nút báo
     * spam — thứ làm hỏng danh tiếng gửi thư của cả domain, không riêng lá thư đó.
     */
    private static String unsubscribeFooter(String unsubscribeUrl) {
        if (unsubscribeUrl == null || unsubscribeUrl.isBlank()) {
            return "";
        }
        return "<hr><p style=\"font-size:12px;color:#666\">"
                + "<a href=\"" + escape(unsubscribeUrl) + "\">Huỷ nhận email thông báo</a></p>";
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
        // Chỉ log loại email + người nhận, KHÔNG log nội dung (OTP, token, link chứa token).
        log.info("[EMAIL {}] Sending to: {}", type, toEmail);

        Map<String, Object> body = Map.of(
                "from", fromAddress,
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