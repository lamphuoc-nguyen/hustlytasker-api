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

    public boolean isLoginIpAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:login:" + ipAddress, LOGIN_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isOtpRequestAllowed(String ipOrEmail) {
        return checkRateLimit("ratelimit:otp:" + ipOrEmail, OTP_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
    }

    public boolean isSignupIpAllowed(String ipAddress) {
        return checkRateLimit("ratelimit:signup:ip:" + ipAddress, SIGNUP_IP_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    public boolean isSignupEmailAllowed(String email) {
        return checkRateLimit("ratelimit:signup:email:" + email, SIGNUP_EMAIL_LIMIT_PER_HOUR, Duration.ofHours(1));
    }

    private boolean checkRateLimit(String key, int limit, Duration window) {
        try {
            Long count = redisTemplate.opsForValue().increment(key);
            if (count != null && count == 1) {
                // If this is the first request, set the expiration window
                redisTemplate.expire(key, window);
            }
            return count != null && count <= limit;
        } catch (Exception e) {
            log.error("Redis error checking rate limit for key: {}", key, e);
            // Fail open if Redis is down? Or fail closed? Usually fail closed for security, but fail open for resilience.
            // Since this is rate limit, we return true to not block legitimate users if Redis is temporarily down.
            return true;
        }
    }
}
