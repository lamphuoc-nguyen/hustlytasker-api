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
     * <p>Hệ Next.js cũ vẫn đang chạy và dùng CHUNG một API key với API này (xem OUTSTANDING §12.5),
     * nên nhìn vào log Resend không thể biết email nào do bên nào gửi. Tag này trả lời được câu đó
     * mà không phải đổi gì ở hệ cũ. Giá trị tag chỉ được chứa chữ/số/gạch dưới/gạch ngang.
     */
    private static final String SOURCE_TAG = "spring-api";

    private final RestClient restClient;
    private final String fromAddress;

    public EmailServiceImpl(
            @Value("${resend.api-key}") String apiKey,
            @Value("${resend.from-email}") String fromEmail,
            @Value("${resend.sender-name}") String senderName
    ) {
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
        String html = "<p>Mã OTP khôi phục mật khẩu của bạn là: <b>" + otpCode + "</b>. "
                + "Mã này có hiệu lực trong 10 phút.</p>";
        send(toEmail, subject, html, "OTP"); // KHÔNG log otpCode (D8)
    }

    @Async
    @Override
    public void sendVerificationEmail(String toEmail, String verificationUrl) {
        String subject = "Xác thực tài khoản - HustlyTasker";
        String html = "<p>Vui lòng nhấp vào liên kết sau để xác thực tài khoản của bạn: "
                + "<a href=\"" + verificationUrl + "\">Xác thực ngay</a></p>";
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
                .append("<p><b>").append(inviterUsername).append("</b> đã mời bạn tham gia workspace <b>")
                .append(workspaceName).append("</b>.</p>");
        if (message != null && !message.isBlank()) {
            html.append("<p>Lời nhắn: ").append(message).append("</p>");
        }
        send(toEmail, subject, html.toString(), "WORKSPACE_INVITATION");
    }

    @Async
    @Override
    public void sendWorkspaceInvitationRespondedEmail(String toEmail, String workspaceName, String targetUsername, boolean accepted) {
        String action = accepted ? "đã chấp nhận" : "đã từ chối";
        String subject = targetUsername + " " + action + " lời mời tham gia " + workspaceName + " - HustlyTasker";
        String html = "<p><b>" + targetUsername + "</b> " + action + " lời mời tham gia workspace <b>" + workspaceName + "</b>.</p>";
        send(toEmail, subject, html, "WORKSPACE_INVITATION_RESPONSE");
    }

    @Async
    @Override
    public void sendTaskAssignedEmail(String toEmail, String taskTitle, String workspaceName) {
        String subject = "Bạn đã được giao một task mới trong " + workspaceName + " - HustlyTasker";
        String html = "<p>Bạn đã được giao task mới có tiêu đề: <b>" + taskTitle + "</b> trong workspace <b>" + workspaceName + "</b>.</p>";
        send(toEmail, subject, html, "TASK_ASSIGNED");
    }

    @Async
    @Override
    public void sendTaskCompletedEmail(String toEmail, String taskTitle, String workspaceName, java.math.BigDecimal wageVND) {
        String subject = "Task đã hoàn tất và được duyệt - HustlyTasker";
        String html = "<p>Task <b>" + taskTitle + "</b> trong workspace <b>" + workspaceName + "</b> đã được hoàn tất và duyệt.</p>"
                + "<p>Số tiền công nhận được: <b>" + (wageVND != null ? wageVND.toPlainString() : "0") + " VND</b>.</p>";
        send(toEmail, subject, html, "TASK_COMPLETED");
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