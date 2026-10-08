package xyz.hustlytasker.mcp.service;

import xyz.hustlytasker.mcp.dto.request.CreateMcpTokenRequest;
import xyz.hustlytasker.mcp.dto.response.CreatedMcpTokenResponse;
import xyz.hustlytasker.mcp.dto.response.McpTokenResponse;

import java.util.List;

/**
 * Quản lý token MCP (BG7 B, D-BG7-9/10). Mọi thành viên có {@code ProfileAccess} (OWNER/ADMIN/USER) tự tạo, xem và thu
 * hồi token của CHÍNH mình; OWNER/ADMIN của profile xem và thu hồi được mọi token trong profile.
 *
 * <p>Chỉ {@link #create} cần tính năng {@code MCP} của gói: hạ gói vẫn xem và thu hồi được token cũ.
 */
public interface McpTokenService {

    /**
     * {@code impersonatorId} (claim của phiên đóng vai, {@code null} khi không đóng vai) khác {@code null} ⇒
     * {@code IMPERSONATE_ACTION_BLOCKED} (BG7 F2): token sống tới 365 ngày, qua cả revert lẫn việc admin bị hạ quyền, và mọi lượt gọi
     * sau đó đứng tên người bị đóng vai — cùng luật đổi mật khẩu / sửa hồ sơ trong phiên đóng vai.
     */
    CreatedMcpTokenResponse create(String userId, String impersonatorId, String profileId, CreateMcpTokenRequest request);

    List<McpTokenResponse> listMine(String userId, String profileId);

    /** Thu hồi token của chính mình. Token đã thu hồi ⇒ không đổi gì (idempotent). */
    void revokeMine(String userId, String profileId, String tokenId);

    List<McpTokenResponse> listForProfile(String userId, String profileId);

    /** OWNER/ADMIN thu hồi bất kỳ token nào trong profile. */
    void revokeInProfile(String userId, String profileId, String tokenId);
}
