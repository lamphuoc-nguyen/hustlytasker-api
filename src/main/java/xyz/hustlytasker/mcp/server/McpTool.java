package xyz.hustlytasker.mcp.server;

import java.util.Map;

/**
 * Một tool của máy chủ MCP. Mọi bean kiểu này được đăng ký vào server lúc khởi động.
 *
 * <p>Luật (D-BG7-7/8/11): {@link #call} chỉ gọi service của module sở hữu dữ liệu với {@code caller.userId()} — không ghi qua
 * repository; ném {@code AppException} cho lỗi nghiệp vụ (thành tool error có mã), mọi lỗi khác bị nuốt thành thông điệp
 * chung ở tầng gọi. {@link #readOnly} ⇒ {@code readOnlyHint}; {@link #destructive} ⇒ {@code destructiveHint}, để client
 * (Claude…) hỏi người dùng trước khi chạy.
 */
public interface McpTool {

    String name();

    String description();

    /** JSON Schema của tham số — SDK tự kiểm trước khi gọi {@link #call}. */
    Map<String, Object> inputSchema();

    boolean readOnly();

    default boolean destructive() {
        return false;
    }

    /** Kết quả trả về thành {@code structuredContent} (và bản JSON trong {@code content}). */
    Object call(McpCallContext context);
}
