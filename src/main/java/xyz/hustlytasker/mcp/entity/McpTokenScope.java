package xyz.hustlytasker.mcp.entity;

/**
 * Phạm vi của một token MCP — chọn lúc tạo, không đổi được sau đó (Q-BG7-1 = a).
 *
 * <p>{@link #READ} chỉ thấy và gọi được tool đọc; {@link #READ_WRITE} gọi được cả tool ghi. Cả hai vẫn bị giới hạn
 * bởi vai trò của chính user trong profile — phạm vi chỉ THU HẸP, không bao giờ mở rộng quyền.
 */
public enum McpTokenScope {
    READ,
    READ_WRITE
}
