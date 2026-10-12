package xyz.hustlytasker.support;

import org.springframework.cache.CacheManager;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;

/**
 * N68 (D-CI-4) — dọn trạng thái dùng chung SAU mỗi lớp test tích hợp, vì context và container giờ sống qua nhiều lớp.
 *
 * <ul>
 *   <li><b>Redis {@code FLUSHALL}</b>: rate limit theo IP, phiên, khoá idempotency… Nhiều lớp đếm IP từ 1, nên bộ đếm của lớp
 *       trước sẽ chặn lớp sau nếu không dọn.</li>
 *   <li><b>Cache của {@link CacheManager}</b> (nếu có): tránh lớp sau đọc bản ghi cache của lớp trước.</li>
 * </ul>
 * DB <b>không</b> dọn — xem {@link AbstractIntegrationTest}.
 */
public class SharedStateCleanupListener extends AbstractTestExecutionListener {

    @Override
    public void afterTestClass(TestContext testContext) {
        if (!testContext.hasApplicationContext()) {
            return;
        }
        ApplicationContext context = testContext.getApplicationContext();
        context.getBeanProvider(RedisConnectionFactory.class).ifAvailable(factory -> {
            try (RedisConnection connection = factory.getConnection()) {
                connection.serverCommands().flushAll();
            }
        });
        context.getBeanProvider(CacheManager.class).ifAvailable(cacheManager ->
                cacheManager.getCacheNames().forEach(name -> {
                    var cache = cacheManager.getCache(name);
                    if (cache != null) {
                        cache.clear();
                    }
                }));
    }
}
