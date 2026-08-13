package xyz.hustlytasker.auth.service;

public interface EmailService {
    void sendOtpEmail(String toEmail, String otpCode);
    void sendVerificationEmail(String toEmail, String verificationUrl);
    void sendPasswordChangedNotification(String toEmail);

    // F03 B2 bước 11: lời mời tham gia workspace. `message` là lời nhắn tuỳ chọn của người mời.
    void sendWorkspaceInvitationEmail(String toEmail, String workspaceName, String inviterUsername, String message);

    // F03 C1/C2 bước 8: báo cho người mời biết lời mời đã được chấp nhận/từ chối.
    void sendWorkspaceInvitationRespondedEmail(String toEmail, String workspaceName, String targetUsername, boolean accepted);
}
