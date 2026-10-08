package xyz.hustlytasker.mcp.server;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * D-BG7-14 — chống tạo trùng khi client AI tự gửi lại {@code create_task} sau timeout ({@code createTask} không có version hay
 * idempotency riêng). Khoá {@code mcp:idem:{userId}:{key}}: {@code SET NX} giá trị {@value #PENDING} TTL 24h ⇒ chạy tạo ⇒ ghi đè
 * bằng id tạo được. Lượt sau cùng khoá: đã có id ⇒ trả lại id đó ({@code replayed}); còn {@value #PENDING} ⇒
 * {@code MCP_IDEMPOTENCY_IN_PROGRESS}. Tạo thất bại ⇒ xoá khoá, gửi lại được. Khoá theo USER, nên hai người trùng khoá không đụng
 * nhau. Redis lỗi ⇒ exception ⇒ tool error chung, không tạo gì.
 */
@Component
@RequiredArgsConstructor
public class McpIdempotency {

    static final Duration TTL = Duration.ofHours(24);
    static final String PENDING = "PENDING";

    private final StringRedisTemplate redis;

    public Outcome once(String userId, String key, Supplier<String> create) {
        String redisKey = "mcp:idem:" + userId + ":" + key;
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(redisKey, PENDING, TTL))) {
            String existing = redis.opsForValue().get(redisKey);
            if (existing == null || PENDING.equals(existing)) {
                throw new AppException(ErrorCode.MCP_IDEMPOTENCY_IN_PROGRESS);
            }
            return new Outcome(existing, true);
        }
        String id;
        try {
            id = create.get();
        } catch (RuntimeException e) {
            redis.delete(redisKey);
            throw e;
        }
        redis.opsForValue().set(redisKey, id, TTL);
        return new Outcome(id, false);
    }

    public record Outcome(String id, boolean replayed) {
    }
}
