package xyz.hustlytasker.auth.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import xyz.hustlytasker.auth.service.EmailService;

import java.util.List;
import java.util.Map;

@Slf4j
@Service
@ConditionalOnProperty(name = "app.email.mock", havingValue = "false", matchIfMissing = true)
public class EmailServiceImpl implements EmailService {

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
        try {
            Map<String, Object> body = Map.of(
                    "from", fromAddress,
                    "to", List.of(toEmail),
                    "subject", subject,
                    "html", html
            );

            restClient.post()
                    .uri("/emails")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            log.error("Failed to send {} email to {}: {}", type, toEmail, e.getMessage());
        }
    }
}