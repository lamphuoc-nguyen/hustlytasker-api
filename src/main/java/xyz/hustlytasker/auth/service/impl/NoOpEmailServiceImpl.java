package xyz.hustlytasker.auth.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.auth.service.EmailService;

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
}