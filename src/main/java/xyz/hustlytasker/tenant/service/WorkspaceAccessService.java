package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.entity.WorkspaceRole;

public interface WorkspaceAccessService {

    /**
     * Ném lỗi generic (WORKSPACE_ACCESS_DENIED) nếu user không phải thành viên Workspace,
     * hoặc role hiện có thấp hơn minRole yêu cầu — không phân biệt 2 trường hợp này qua response
     * để tránh lộ thông tin tồn tại của Workspace (chặn dò UUID).
     */
    void verifyAccess(String userId, String workspaceId, WorkspaceRole minRole);

    /**
     * AF A3 (N44 (4), D-AF-4): cùng kiểm quyền như {@link #verifyAccess} nhưng KHÔNG hỏi khoá LOCKED theo gói. Chỉ cho allowlist
     * (Q-AF-7 = (b)): cây/thư mục/manifest/link tải review, danh sách + PDF hoá đơn — những đường để người dùng lấy dữ liệu về
     * khi gói đã khoá. Mọi chỗ khác dùng {@link #verifyAccess}.
     */
    void verifyAccessIgnoringLock(String userId, String workspaceId, WorkspaceRole minRole);
}
