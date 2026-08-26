package xyz.hustlytasker.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import xyz.hustlytasker.auth.service.impl.EmailServiceImpl;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Live smoke test — gửi email THẬT qua Resend bằng credential thật trong `.env`.
 *
 * <p>KHÔNG chạy trong suite thường: cả class bị tắt trừ khi có biến môi trường
 * {@code EMAIL_LIVE_TEST=true}. Lý do tồn tại: mọi test khác đều mock {@link EmailService}
 * (profile local đặt {@code app.email.mock: true} → {@code NoOpEmailServiceImpl}), nên trước file
 * này chưa có test nào chứng minh đường đi thật tới Resend hoạt động.
 *
 * <p>Cách chạy (PowerShell):
 * <pre>
 *   $env:EMAIL_LIVE_TEST="true"; $env:EMAIL_LIVE_TEST_TO="ai-do@example.com"
 *   ./mvnw test "-Dtest=EmailServiceLiveTest"
 * </pre>
 *
 * <p>Cách assert: từ 2026-08-26 {@code EmailServiceImpl.send()} ném
 * {@link EmailDeliveryException} khi Resend từ chối, nên chỉ cần gọi là đủ — test đỏ nghĩa là email
 * không đi được. (Bản đầu tiên của file này phải cắm một logback appender để dò log ERROR, vì hồi đó
 * {@code send()} nuốt hết exception.)
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@EnabledIfEnvironmentVariable(named = "EMAIL_LIVE_TEST", matches = "true")
class EmailServiceLiveTest {

    private static final String TO = System.getenv().getOrDefault("EMAIL_LIVE_TEST_TO", "");

    private String apiKey;
    private String fromEmail;
    private String senderName;
    private EmailService emailService;

    @BeforeEach
    void setUp() throws InterruptedException {
        assertThat(TO).as("EMAIL_LIVE_TEST_TO phải được set").isNotBlank();

        apiKey = System.getenv("RESEND_API_KEY");
        fromEmail = System.getenv("RESEND_FROM_EMAIL");
        senderName = System.getenv().getOrDefault("EMAIL_SENDER_NAME", "HustlyTasker");
        assertThat(apiKey).as("RESEND_API_KEY phải được set").isNotBlank();
        assertThat(fromEmail).as("RESEND_FROM_EMAIL phải được set").isNotBlank();

        // Gọi thẳng impl (không qua Spring context) → @Async không áp dụng, mỗi send là đồng bộ và
        // EmailDeliveryException ném thẳng vào test thay vì rơi vào AsyncConfig.
        emailService = new EmailServiceImpl(apiKey, fromEmail, senderName);

        // Resend giới hạn 2 request/giây — giãn nhịp để không dính 429 (send() có retry, nhưng test
        // không nên dựa vào retry để xanh).
        Thread.sleep(700);
    }

    @Test
    @Order(1)
    @DisplayName("1/7 · OTP khôi phục mật khẩu")
    void sendOtpEmail() {
        emailService.sendOtpEmail(TO, "482913");
    }

    @Test
    @Order(2)
    @DisplayName("2/7 · Xác thực tài khoản")
    void sendVerificationEmail() {
        emailService.sendVerificationEmail(TO, "https://hustlytasker.xyz/api/auth/verify-email?token=live-test-token");
    }

    @Test
    @Order(3)
    @DisplayName("3/7 · Cảnh báo đổi mật khẩu")
    void sendPasswordChangedNotification() {
        emailService.sendPasswordChangedNotification(TO);
    }

    @Test
    @Order(4)
    @DisplayName("4/7 · Lời mời workspace")
    void sendWorkspaceInvitationEmail() {
        emailService.sendWorkspaceInvitationEmail(TO, "Live Test Workspace", "live_tester",
                "Đây là email kiểm thử thật, không cần hành động gì.");
    }

    @Test
    @Order(5)
    @DisplayName("5/7 · Phản hồi lời mời workspace")
    void sendWorkspaceInvitationRespondedEmail() {
        emailService.sendWorkspaceInvitationRespondedEmail(TO, "Live Test Workspace", "live_invitee", true);
    }

    @Test
    @Order(6)
    @DisplayName("6/7 · Giao task mới")
    void sendTaskAssignedEmail() {
        emailService.sendTaskAssignedEmail(TO, "Live Test · Dựng video demo", "Live Test Workspace");
    }

    @Test
    @Order(7)
    @DisplayName("7/7 · Task hoàn tất kèm tiền công")
    void sendTaskCompletedEmail() {
        emailService.sendTaskCompletedEmail(TO, "Live Test · Dựng video demo", "Live Test Workspace",
                new BigDecimal("1500000"));
    }

    @Test
    @Order(8)
    @DisplayName("8 · API key sai thì ném EmailDeliveryException, không im lặng")
    void invalidApiKeyFailsLoudly() {
        // Đây là bài test cho chính cái bug đã tìm ra: trước đây key sai chỉ sinh một dòng log rồi
        // caller vẫn coi như gửi xong. 401 không nằm trong nhóm retry nên fail ngay, không chờ 3 lượt.
        EmailService broken = new EmailServiceImpl("re_invalid_key_for_test", fromEmail, senderName);

        assertThatThrownBy(() -> broken.sendPasswordChangedNotification(TO))
                .isInstanceOf(EmailDeliveryException.class)
                .hasMessageContaining("PASSWORD_CHANGED")
                .hasMessageContaining(TO)
                .hasMessageContaining("401");
    }
}
