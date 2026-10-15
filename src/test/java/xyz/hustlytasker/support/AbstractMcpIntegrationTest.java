package xyz.hustlytasker.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * N68 (D-CI-2) — nhóm test MCP chỉ cần nới trần gọi/ghi để không vướng rate limit khi gọi nhiều tool. Khai ở MỘT chỗ để các
 * lớp trong nhóm dùng chung một context. Lớp cần trần khác (vd. ghim chính rate limit) thì khai khoá riêng, context riêng.
 */
public abstract class AbstractMcpIntegrationTest extends AbstractIntegrationTest {

    @DynamicPropertySource
    static void mcpLimits(DynamicPropertyRegistry registry) {
        registry.add("app.mcp.calls-per-minute", () -> 1000);
        registry.add("app.mcp.writes-per-minute", () -> 1000);
    }
}
