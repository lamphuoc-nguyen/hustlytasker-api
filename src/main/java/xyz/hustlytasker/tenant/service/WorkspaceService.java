package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.response.LandingResponse;
import xyz.hustlytasker.tenant.dto.response.RolloverResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceMemberResponse;

import java.util.List;

public interface WorkspaceService {

    LandingResponse getLanding(String userId, String profileId);

    List<WorkspaceMemberResponse> getMembers(String userId, String workspaceId);

    void deleteWorkspace(String userId, String workspaceId);

    void restoreWorkspace(String userId, String workspaceId);

    RolloverResponse rollover(String userId, String workspaceId);

    /**
     * F2: hard-delete mọi Workspace SOFT_DELETED đã hết cửa sổ khôi phục 30 ngày.
     * Trả về số lượng đã xoá thành công — dùng cho scheduler log kết quả.
     */
    int hardDeleteExpiredWorkspaces();
}
