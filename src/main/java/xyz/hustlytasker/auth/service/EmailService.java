package xyz.hustlytasker.auth.service;

public interface EmailService {
    void sendOtpEmail(String toEmail, String otpCode);
    void sendVerificationEmail(String toEmail, String verificationUrl);
    void sendPasswordChangedNotification(String toEmail);
}
