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

    /** Chỉ ảnh hưởng câu chữ trong email PIN; khớp default của `app.review.share.pin-ttl-minutes`. */
    private static final int PIN_TTL_MINUTES = 10;

    private static final String RESEND_BASE_URL = "https://api.resend.com";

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
        emailService = new EmailServiceImpl(apiKey, fromEmail, senderName, PIN_TTL_MINUTES, RESEND_BASE_URL);

        // Resend giới hạn 2 request/giây — giãn nhịp để không dính 429 (send() có retry, nhưng test
        // không nên dựa vào retry để xanh).
        Thread.sleep(700);
    }

    @Test
    @Order(1)
    @DisplayName("1/9 · OTP khôi phục mật khẩu")
    void sendOtpEmail() {
        emailService.sendOtpEmail(TO, "482913");
    }

    @Test
    @Order(2)
    @DisplayName("2/9 · Xác thực tài khoản")
    void sendVerificationEmail() {
        emailService.sendVerificationEmail(TO, "https://hustlytasker.xyz/api/auth/verify-email?token=live-test-token");
    }

    @Test
    @Order(3)
    @DisplayName("3/9 · Cảnh báo đổi mật khẩu")
    void sendPasswordChangedNotification() {
        emailService.sendPasswordChangedNotification(TO);
    }

    @Test
    @Order(4)
    @DisplayName("4/9 · Lời mời workspace")
    void sendWorkspaceInvitationEmail() {
        emailService.sendWorkspaceInvitationEmail(TO, "Live Test Workspace", "live_tester",
                "Đây là email kiểm thử thật, không cần hành động gì.");
    }

    @Test
    @Order(5)
    @DisplayName("5/9 · Phản hồi lời mời workspace")
    void sendWorkspaceInvitationRespondedEmail() {
        emailService.sendWorkspaceInvitationRespondedEmail(TO, "Live Test Workspace", "live_invitee", true);
    }

    @Test
    @Order(6)
    @DisplayName("6/9 · Giao task mới")
    void sendTaskAssignedEmail() {
        emailService.sendTaskAssignedEmail(TO, "Live Test · Dựng video demo", "Live Test Workspace");
    }

    @Test
    @Order(7)
    @DisplayName("7/9 · Task hoàn tất kèm tiền công")
    void sendTaskCompletedEmail() {
        emailService.sendTaskCompletedEmail(TO, "Live Test · Dựng video demo", "Live Test Workspace",
                new BigDecimal("1500000"));
    }

    @Test
    @Order(8)
    @DisplayName("8/9 · PIN xác minh email của khách (F08 D2)")
    void sendGuestSubscriptionPin() {
        emailService.sendGuestSubscriptionPin(TO, "482913", "Live Test Share", MailBrand.product());
    }

    @Test
    @Order(9)
    @DisplayName("9/9 · Báo khách có bản mới, kèm link huỷ đăng ký (F08 D4)")
    void sendGuestAssetReadyEmail() {
        emailService.sendGuestAssetReadyEmail(TO, "Live Test · Bản dựng cuối",
                "https://hustlytasker.xyz/r/live-test-slug",
                "https://hustlytasker.xyz/r/unsubscribe?token=live-test-token", MailBrand.product());
    }

    @Test
    @Order(10)
    @DisplayName("10 · API key sai thì ném EmailDeliveryException, không im lặng")
    void invalidApiKeyFailsLoudly() {
        // Đây là bài test cho chính cái bug đã tìm ra: trước đây key sai chỉ sinh một dòng log rồi
        // caller vẫn coi như gửi xong. 401 không nằm trong nhóm retry nên fail ngay, không chờ 3 lượt.
        EmailService broken = new EmailServiceImpl("re_invalid_key_for_test", fromEmail, senderName, PIN_TTL_MINUTES,
                RESEND_BASE_URL);

        assertThatThrownBy(() -> broken.sendPasswordChangedNotification(TO))
                .isInstanceOf(EmailDeliveryException.class)
                .hasMessageContaining("PASSWORD_CHANGED")
                .hasMessageContaining(TO)
                .hasMessageContaining("401");
    }

    /**
     * OC F1 (BG6) — câu hỏi duy nhất test giả không trả lời được: Resend có nhận tên người gửi đã mã hoá RFC 2047
     * ({@code =?UTF-8?B?…?= <addr>}) không, và hộp thư có hiện đúng "Công ty Truyền thông Ánh Dương" không. Test xanh ⇒
     * Resend nhận; mở hộp thư để kiểm tên hiển thị và tiêu đề "Mã xác minh email - Công ty Truyền thông Ánh Dương".
     */
    @Test
    @Order(11)
    @DisplayName("11 · OC F1: thư white-label, tên agency tiếng Việt (RFC 2047) — mở hộp thư kiểm tên người gửi")
    void whiteLabelledMailWithAVietnameseAgencyName() {
        emailService.sendGuestSubscriptionPin(TO, "482913", "Live Test Share",
                new MailBrand("Công ty Truyền thông Ánh Dương", true));
    }
}
