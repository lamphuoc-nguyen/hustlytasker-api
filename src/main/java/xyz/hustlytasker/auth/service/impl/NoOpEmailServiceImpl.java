package xyz.hustlytasker.auth.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.MailBrand;

@Slf4j
@Service
@ConditionalOnProperty(name = "app.email.mock", havingValue = "true")
public class NoOpEmailServiceImpl implements EmailService {

    @Override
    public void sendOtpEmail(String toEmail, String otpCode) {
        log.warn("[DEV EMAIL - NOT SENT] OTP for {} => {}", toEmail, otpCode);
    }

    @Override
    public void sendVerificationEmail(String toEmail, String verificationUrl) {
        log.warn("[DEV EMAIL - NOT SENT] Verify link for {} => {}", toEmail, verificationUrl);
    }

    @Override
    public void sendPasswordChangedNotification(String toEmail) {
        log.warn("[DEV EMAIL - NOT SENT] Password changed alert for {}", toEmail);
    }

    @Override
    public void sendWorkspaceInvitationEmail(String toEmail, String workspaceName, String inviterUsername, String message) {
        log.warn("[DEV EMAIL - NOT SENT] Workspace invitation for {} => workspace={}, inviter={}, message={}",
                toEmail, workspaceName, inviterUsername, message);
    }

    @Override
    public void sendAgencyInvitationEmail(String toEmail, String agencyName, String inviterUsername, String message) {
        log.warn("[DEV EMAIL - NOT SENT] Agency invitation for {} => agency={}, inviter={}, message={}",
                toEmail, agencyName, inviterUsername, message);
    }

    @Override
    public void sendAgencyInvitationRespondedEmail(String toEmail, String agencyName, String targetUsername, boolean accepted) {
        log.warn("[DEV EMAIL - NOT SENT] Agency invitation response for {} => agency={}, target={}, accepted={}",
                toEmail, agencyName, targetUsername, accepted);
    }

    @Override
    public void sendWorkspaceInvitationRespondedEmail(String toEmail, String workspaceName, String targetUsername, boolean accepted) {
        log.warn("[DEV EMAIL - NOT SENT] Workspace invitation response for {} => workspace={}, target={}, accepted={}",
                toEmail, workspaceName, targetUsername, accepted);
    }

    @Override
    public void sendTaskAssignedEmail(String toEmail, String taskTitle, String workspaceName) {
        log.warn("[DEV EMAIL - NOT SENT] Task assigned for {} => task={}, workspace={}",
                toEmail, taskTitle, workspaceName);
    }

    @Override
    public void sendTaskCompletedEmail(String toEmail, String taskTitle, String workspaceName, java.math.BigDecimal wageVND) {
        log.warn("[DEV EMAIL - NOT SENT] Task completed for {} => task={}, workspace={}, wageVND={}",
                toEmail, taskTitle, workspaceName, wageVND);
    }

    @Override
    public void sendGuestSubscriptionPin(String toEmail, String pin, String shareName, MailBrand brand) {
        // Log CẢ pin ở đây là cố ý và chỉ đúng ở bản NoOp: profile local không gửi thư thật, nên đây
        // là đường DUY NHẤT để test thủ công lấy được mã. Cùng khuôn dòng OTP ngay đầu file này.
        log.warn("[DEV EMAIL - NOT SENT] Guest subscription PIN for {} => pin={}, share={}, brand={}",
                toEmail, pin, shareName, brand);
    }

    @Override
    public void sendPortalNotifyPin(String toEmail, String pin, String clientDisplayName, MailBrand brand) {
        log.warn("[DEV EMAIL - NOT SENT] Portal notify PIN for {} => pin={}, client={}, brand={}",
                toEmail, pin, clientDisplayName, brand);
    }

    @Override
    public void sendNotificationEmail(String toEmail, String title, String body, String unsubscribeUrl) {
        log.warn("[DEV EMAIL - NOT SENT] Notification for {} => title={}, body={}, unsubscribe={}",
                toEmail, title, body, unsubscribeUrl);
    }

    @Override
    public void sendNotificationDigestEmail(String toEmail, String digestMode, java.util.List<String> lines,
                                            String unsubscribeUrl) {
        // Log CẢ danh sách dòng: profile local không gửi thư thật, nên đây là đường duy nhất để một
        // phiên test thủ công kiểm chứng digest gom đúng những gì — cùng lý lẽ dòng PIN ở trên.
        log.warn("[DEV EMAIL - NOT SENT] Notification digest ({}) for {} => {} dòng: {}, unsubscribe={}",
                digestMode, toEmail, lines.size(), lines, unsubscribeUrl);
    }

    @Override
    public void sendInvoiceCreatedEmail(String toEmail, String invoiceNumber, java.math.BigDecimal totalDue,
                                        String currency, MailBrand brand) {
        log.warn("[DEV EMAIL - NOT SENT] Invoice created for {} => invoiceNumber={}, totalDue={}{}, brand={}",
                toEmail, invoiceNumber, currency, totalDue, brand);
    }

    @Override
    public void sendProjectGuestInvitationEmail(String toEmail, String projectName, String roleLabel,
                                                String portalUrl, java.time.LocalDateTime expiresAt, MailBrand brand) {
        // Local profile only: the link is logged so a developer can open it (no mail is sent here).
        log.warn("[DEV EMAIL - NOT SENT] Project guest invitation for {} => project={}, role={}, expiresAt={}, url={}, brand={}",
                toEmail, projectName, roleLabel, expiresAt, portalUrl, brand);
    }

    @Override
    public void sendClientMessageEmail(String toEmail, String subject, java.util.List<String> paragraphs,
                                       String actionLabel, String actionUrl, String footnote, String unsubscribeUrl,
                                       MailBrand brand) {
        // Local profile only (app.email.mock=true): the link is logged so a developer can open the personal link.
        log.warn("[DEV EMAIL - NOT SENT] Client message for {} => subject={}, body={}, action={} {}, unsubscribe={}, brand={}",
                toEmail, subject, paragraphs, actionLabel, actionUrl, unsubscribeUrl, brand);
    }
}