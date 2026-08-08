package xyz.hustlytasker.auth.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.auth.service.EmailService;

@Slf4j
@Service
@RequiredArgsConstructor
public class EmailServiceImpl implements EmailService {

    private final JavaMailSender mailSender;

    @Async
    @Override
    public void sendOtpEmail(String toEmail, String otpCode) {
        log.info("[EMAIL OTP] Sending OTP code {} to email: {}", otpCode, toEmail);
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setTo(toEmail);
            message.setSubject("Mã OTP khôi phục mật khẩu - HustlyTasker");
            message.setText("Mã OTP khôi phục mật khẩu của bạn là: " + otpCode + ". Mã này có hiệu lực trong 10 phút.");
            mailSender.send(message);
        } catch (Exception e) {
            log.error("Failed to send OTP email to {}: {}", toEmail, e.getMessage());
        }
    }

    @Async
    @Override
    public void sendVerificationEmail(String toEmail, String verificationUrl) {
        log.info("[EMAIL VERIFICATION] Sending verification link {} to email: {}", verificationUrl, toEmail);
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setTo(toEmail);
            message.setSubject("Xác thực tài khoản - HustlyTasker");
            message.setText("Vui lòng nhấp vào liên kết sau để xác thực tài khoản của bạn: " + verificationUrl);
            mailSender.send(message);
        } catch (Exception e) {
            log.error("Failed to send verification email to {}: {}", toEmail, e.getMessage());
        }
    }

    @Async
    @Override
    public void sendPasswordChangedNotification(String toEmail) {
        log.info("[EMAIL NOTIFICATION] Sending password change alert to email: {}", toEmail);
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setTo(toEmail);
            message.setSubject("Cảnh báo an toàn: Mật khẩu đã được thay đổi - HustlyTasker");
            message.setText("Mật khẩu tài khoản của bạn vừa được thay đổi thành công. Nếu bạn không thực hiện thay đổi này, vui lòng liên hệ bộ phận hỗ trợ ngay lập tức.");
            mailSender.send(message);
        } catch (Exception e) {
            log.error("Failed to send password changed notification email to {}: {}", toEmail, e.getMessage());
        }
    }
}
