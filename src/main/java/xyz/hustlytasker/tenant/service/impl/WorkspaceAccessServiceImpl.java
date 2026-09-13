package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

@Service
@RequiredArgsConstructor
public class WorkspaceAccessServiceImpl implements WorkspaceAccessService {

    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceRepository workspaceRepository;
    private final ProfileQuotaPort profileQuotaPort;

    /**
     * AF A3 (N44 (4), D-AF-4): quyền TRƯỚC, khoá gói SAU — người ngoài workspace nhận lỗi quyền, không phải trạng thái thanh toán
     * của tổ chức khác. Workspace không có dòng (chỉ xảy ra ở unit test với mock) ⇒ bỏ qua bước khoá: FK bảo đảm member luôn
     * trỏ vào workspace thật, và mọi service đều nạp Workspace ngay sau guard này nên id bịa vẫn chết ở đó.
     */
    @Override
    public void verifyAccess(String userId, String workspaceId, WorkspaceRole minRole) {
        verifyAccessIgnoringLock(userId, workspaceId, minRole);
        workspaceRepository.findById(workspaceId).map(Workspace::getProfileId).ifPresent(profileQuotaPort::assertStaffAccessAllowed);
    }

    @Override
    public void verifyAccessIgnoringLock(String userId, String workspaceId, WorkspaceRole minRole) {
        WorkspaceMember member = workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (!member.getRole().isAtLeast(minRole)) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
    }
}
