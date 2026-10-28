package xyz.hustlytasker.task.util;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * "Duplicate task" {@code idempotencyKey} — the same semantics as MCP {@code create_task} (D-BG7-14, {@code McpIdempotency};
 * the web create has none of its own): key {@code task:dup:idem:{userId}:{key}} is {@code SET NX} to {@value #PENDING} for
 * 24 h, the copy is made (its transaction committed), then the key holds the new task's id. The same key again: the id there
 * = that task is answered again ({@code replayed}); still {@value #PENDING} = {@code MCP_IDEMPOTENCY_IN_PROGRESS} (1421). A
 * failed copy deletes the key, so a retry may run. Per user, so two people's keys never meet. Called OUTSIDE the copy's
 * transaction (the controller), so a stored id always names a committed task.
 */
@Component
@RequiredArgsConstructor
public class TaskDuplicateIdempotency {

    static final Duration TTL = Duration.ofHours(24);
    static final String PENDING = "PENDING";

    private final StringRedisTemplate redis;

    public Outcome once(String userId, String key, Supplier<String> create) {
        String redisKey = "task:dup:idem:" + userId + ":" + key;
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
