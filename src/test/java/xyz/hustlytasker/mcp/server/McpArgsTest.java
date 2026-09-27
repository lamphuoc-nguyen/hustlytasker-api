package xyz.hustlytasker.mcp.server;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * BG7 F1 (mutant F-5 sống sót): qua giao thức, schema của SDK chặn {@code size > 50} trước khi tool chạy, nên không test tích hợp
 * nào chạm được trần trong Java. Trần này là lớp thứ hai (tool gọi thẳng, schema đổi, SDK đổi cách kiểm) — ghim bằng unit test.
 */
class McpArgsTest {

    @Test
    void pageSizeIsCappedAtFiftyEvenWhenTheSchemaIsBypassed() {
        assertEquals(McpArgs.MAX_PAGE_SIZE, McpArgs.pageSize(Map.of("size", 5_000)));
        assertEquals(McpArgs.MAX_PAGE_SIZE, McpArgs.pageSize(Map.of("size", 51L)));
        assertEquals(7, McpArgs.pageSize(Map.of("size", 7)));
        assertEquals(McpArgs.DEFAULT_PAGE_SIZE, McpArgs.pageSize(Map.of("size", 0)));
        assertEquals(McpArgs.DEFAULT_PAGE_SIZE, McpArgs.pageSize(Map.of()));
        assertEquals(McpArgs.MAX_PAGE_SIZE, McpArgs.taskPage(Map.of("size", 1_000)).getPageSize());
    }
}
