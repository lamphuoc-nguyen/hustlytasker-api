package xyz.hustlytasker.auth.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Slf4j
@Service
@RequiredArgsConstructor
public class RateLimitService {

    private final StringRedisTemplate redisTemplate;

    private static final int LOGIN_LIMIT_PER_MINUTE = 10;
    private static final int OTP_LIMIT_PER_MINUTE = 5;
    private static final int SIGNUP_IP_LIMIT_PER_HOUR = 5;
    private static final int SIGNUP_EMAIL_LIMIT_PER_HOUR = 3;
    private static final int PROFILE_CREATE_LIMIT_PER_HOUR = 10;
    private static final int WORKSPACE_CREATE_LIMIT_PER_HOUR = 20;
    private static final int INVITE_CALLER_LIMIT_PER_HOUR = 40;
    private static final int INVITE_TARGET_LIMIT_PER_DAY = 5;
    private static final int MARKETPLACE_TOGGLE_LIMIT_PER_HOUR = 20;
    private static final int TASK_CLAIM_LIMIT_PER_HOUR = 60;

    public boolean isLoginIpAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:login:" + ipAddress, LOGIN_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    // F01-9: tách theo namespace riêng, đúng pattern signup:ip / signup:email ở dưới — trước
    // đây email và IP dùng chung 1 prefix "ratelimit:otp:", 2 loại định danh khác hẳn nhau
    // chia chung 1 không gian key (lệch chuẩn nội bộ so với chính các method khác trong class này).
    public boolean isOtpRequestAllowedByEmail(String email) {
        return checkRateLimit("ratelimit:otp:email:" + email, OTP_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isOtpRequestAllowedByIp(String ipAddress) {
        return checkRateLimit("ratelimit:otp:ip:" + ipAddress, OTP_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isSignupIpAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:signup:ip:" + ipAddress, SIGNUP_IP_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isSignupEmailAllowed(String email) {
        return checkRateLimit("ratelimit:signup:email:" + email, SIGNUP_EMAIL_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isProfileCreateAllowed(String userId) {
        return checkRateLimit("ratelimit:profile:create:" + userId, PROFILE_CREATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isWorkspaceCreateAllowed(String userId) {
        return checkRateLimit("ratelimit:workspace:create:" + userId, WORKSPACE_CREATE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // F03 B2 bước 4: chống 1 caller (ADMIN của bất kỳ workspace nào) spam gửi lời mời.
    public boolean isInviteCallerAllowed(String userId) {
        return checkRateLimit("ratelimit:invite:caller:" + userId, INVITE_CALLER_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // F03 B2 bước 6: chống 1 người bị mời liên tục vào cùng 1 workspace (spam target).
    public boolean isInviteTargetAllowed(String workspaceId, String targetUserId) {
        return checkRateLimit("ratelimit:invite:target:" + workspaceId + ":" + targetUserId,
                INVITE_TARGET_LIMIT_PER_DAY, Duration.ofDays(1));
    }

    // F04 B6: Rate limit tạo task (cả đơn lẻ và batch).
    public boolean isTaskCreateAllowed(String userId) {
        return isTaskCreateAllowed(userId, 1);
    }

    public boolean isTaskCreateAllowed(String userId, int count) {
        // Tối đa 200 task/giờ/user
        return checkRateLimit("ratelimit:task:create:" + userId, count, 200, Duration.ofHours(1));
    }

    // F05 A7/B2: chống admin bật/tắt phiên chợ liên tục (spam cả team), key theo workspaceId chứ
    // không theo userId — trần áp cho cả workspace, không phải cho riêng 1 admin.
    public boolean isMarketplaceToggleAllowed(String workspaceId) {
        return checkRateLimit("ratelimit:workspace:marketplace-toggle:" + workspaceId,
                MARKETPLACE_TOGGLE_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    // F05 A7: chống 1 editor script spam claim để giành task trên phiên chợ — key theo userId (khác
    // toggle ở trên vốn key theo workspaceId), namespace riêng "ratelimit:task:claim:" theo đúng bài
    // học F01-9 (không dùng chung prefix cho 2 loại định danh khác nhau).
    public boolean isTaskClaimAllowed(String userId) {
        return checkRateLimit("ratelimit:task:claim:" + userId, TASK_CLAIM_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    private boolean checkRateLimit(String key, int limit, Duration window) {
        return checkRateLimit(key, 1, limit, window);
    }

    private boolean checkRateLimit(String key, int delta, int limit, Duration window) {
        try {
            Long count = redisTemplate.opsForValue().increment(key, delta);
            if (count != null && count == delta) {
                // If this is the first request, set the expiration window
                redisTemplate.expire(key, window);
            }
            return count != null && count <= limit;
        } catch (Exception e) {
            log.error("Redis error checking rate limit for key: {}", key, e);
            // Fail CLOSED: đây là control chống brute-force/credential-stuffing
            return false;
        }
    }
}
