package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

@Data
@Builder
public class LandingResponse {
    // null nếu user chưa là thành viên workspace nào trong Profile này (FE tự route sang trang chọn/tạo workspace).
    private String workspaceId;
    private WorkspaceRole role;
}
