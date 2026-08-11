package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.entity.WorkspaceRole;

public interface WorkspaceAccessService {

    /**
     * Ném lỗi generic (WORKSPACE_ACCESS_DENIED) nếu user không phải thành viên Workspace,
     * hoặc role hiện có thấp hơn minRole yêu cầu — không phân biệt 2 trường hợp này qua response
     * để tránh lộ thông tin tồn tại của Workspace (chặn dò UUID).
     */
    void verifyAccess(String userId, String workspaceId, WorkspaceRole minRole);
}
