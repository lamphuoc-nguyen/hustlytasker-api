package xyz.hustlytasker.auth.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.auth.repository.EmailVerificationTokenRepository;
import xyz.hustlytasker.auth.repository.LoginAttemptRepository;
import xyz.hustlytasker.auth.repository.PasswordResetOTPRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * F16 D5 — {@code CronAuthCleanup} của class diagram (edge #15/#16/#17). Cron ĐẦU TIÊN của module
 * {@code auth}: trước lượt này, ba bảng chứng thực dưới đây <b>không có bất kỳ đường xoá theo tuổi nào</b>.
 *
 * <h2>Ba vị ngữ, đúng như diagram vẽ — và literal ở đây cũng chính là an toàn</h2>
 * <ul>
 *   <li>{@code EmailVerificationToken}: {@code expiresAt < now}</li>
 *   <li>{@code PasswordResetOTP}: {@code expiresAt < now} <b>hoặc</b> {@code consumedAt < now - 7d}</li>
 *   <li>{@code LoginAttempt}: {@code createdAt < now - 90d}</li>
 * </ul>
 * Hai cột diagram KHÔNG vẽ ({@code EmailVerificationToken.usedAt}, {@code PasswordResetOTP.invalidatedAt})
 * <b>không cần vế riêng</b>, và đó là kết luận từ việc đọc schema chứ không phải bỏ qua: dòng mang hai
 * cột đó vẫn giữ nguyên {@code expiresAt} của mình, mà cửa sổ sống của token/OTP tính bằng phút-giờ —
 * nên vế thứ nhất đã gom chúng vào trong vòng chưa tới một ngày. Thêm vị ngữ ở đây là phát minh ra một
 * chính sách lưu trữ mà không ai quyết định.
 *
 * <h2>Vì sao xoá ở đây không mất mát gì</h2>
 * Một token/OTP hết hạn đã bị chính đường đăng nhập từ chối trước khi cron chạy
 * ({@code findByTokenHashAndPurposeAndUsedAtIsNull} + kiểm hạn, {@code findLatestActiveOtpForUpdate} có
 * sẵn vế {@code expiresAt > now}). Cùng lý lẽ {@code GuestShareJanitor} đã viết cho
 * {@code ShareLinkUnlock}: dọn một dòng đã hết quyền không đổi gì với người dùng.
 *
 * <h2>{@code LoginAttempt} là ca khác hẳn — đọc kỹ trước khi đổi con số 90 ngày</h2>
 * Khoá ngoại {@code LoginAttempt_userId_fkey} là {@code ON DELETE SET NULL} — <b>cố ý khác</b> hai bảng
 * bên cạnh (cả hai đều CASCADE). Nghĩa là kể cả xoá {@code User} cũng chỉ để lại dòng với
 * {@code userId = NULL}, và {@code emailTried} là {@code NOT NULL} nên dòng đó vẫn đọc được. <b>Sweep
 * này là đường DUY NHẤT bảng đó co lại.</b>
 *
 * <p>90 ngày hiện tại là chính sách <i>tự do</i>: hai query đọc của
 * {@code LoginAttemptRepository} ({@code countRecentFailedAttemptsByEmail}, {@code countAttemptsByIpSince})
 * <b>chưa có caller nào</b> trong cây — {@code OPEN_ITEMS.md} <b>N15</b>, bảng này đang CHỈ-GHI. Ngày N15
 * được nối dây thật, cửa sổ khoá brute-force sẽ tính bằng phút/giờ, nên 90 ngày vẫn dư — nhưng phải đọc
 * lại lúc đó thay vì cho là hiển nhiên. F16 <b>không</b> nối N15: bật lại một cơ chế chống brute-force
 * chưa từng chạy là quyết định bảo mật riêng, không phải việc kèm của một cron dọn dẹp.
 *
 * <h2>Cùng khuôn với {@code NotificationCleanupScheduler}</h2>
 * UTC pin cả hai nửa (D3), ba câu {@code DELETE} gộp với transaction nằm trên chính query, mỗi câu bọc
 * try/catch riêng để một bảng hỏng không kéo hai bảng kia theo, và một dòng log tổng kết vì không có
 * response HTTP nào làm bằng chứng (D1).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthCleanupScheduler {

    private final EmailVerificationTokenRepository emailVerificationTokenRepository;
    private final PasswordResetOTPRepository passwordResetOTPRepository;
    private final LoginAttemptRepository loginAttemptRepository;
    /** F05 A9 — đồng hồ tiêm được; ba cửa sổ ở đây tính bằng ngày, không test được nếu phải chờ thật. */
    private final Clock clock;

    @Value("${app.auth.cleanup.otp-consumed-retention-days:7}")
    private int otpConsumedRetentionDays;

    @Value("${app.auth.cleanup.login-attempt-retention-days:90}")
    private int loginAttemptRetentionDays;

    /**
     * 03:30 UTC hằng ngày — khoảng trống giữa {@code NotificationCleanupScheduler} (03:20) và
     * {@code GuestShareJanitor} (03:40). Xem D13/H20: pool scheduler là 1 thread và các cron nặng phải
     * xếp hàng chứ không chồng lên nhau.
     */
    @Scheduled(cron = "0 30 3 * * *", zone = "UTC")
    public void cleanupExpiredAuthArtifacts() {
        LocalDateTime now = LocalDateTime.now(clock.withZone(ZoneOffset.UTC));

        int tokens = 0;
        try {
            tokens = emailVerificationTokenRepository.deleteExpired(now);
        } catch (RuntimeException e) {
            log.error("F16 auth-cleanup: sweep EmailVerificationToken hỏng", e);
        }

        int otps = 0;
        try {
            otps = passwordResetOTPRepository.deleteExpiredOrConsumedBefore(
                    now, now.minusDays(otpConsumedRetentionDays));
        } catch (RuntimeException e) {
            log.error("F16 auth-cleanup: sweep PasswordResetOTP hỏng", e);
        }

        int attempts = 0;
        try {
            attempts = loginAttemptRepository.deleteOlderThan(now.minusDays(loginAttemptRetentionDays));
        } catch (RuntimeException e) {
            log.error("F16 auth-cleanup: sweep LoginAttempt hỏng", e);
        }

        log.info("F16 auth-cleanup: xoá {} EmailVerificationToken hết hạn, {} PasswordResetOTP "
                        + "(hết hạn hoặc đã dùng >{} ngày), {} LoginAttempt (>{} ngày)",
                tokens, otps, otpConsumedRetentionDays, attempts, loginAttemptRetentionDays);
    }
}
