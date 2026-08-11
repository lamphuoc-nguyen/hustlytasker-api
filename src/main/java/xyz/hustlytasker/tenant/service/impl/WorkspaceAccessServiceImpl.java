package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

@Service
@RequiredArgsConstructor
public class WorkspaceAccessServiceImpl implements WorkspaceAccessService {

    private final WorkspaceMemberRepository workspaceMemberRepository;

    @Override
    public void verifyAccess(String userId, String workspaceId, WorkspaceRole minRole) {
        WorkspaceMember member = workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));

        // WorkspaceRole khai báo theo thứ tự OWNER, ADMIN, MEMBER -> ordinal nhỏ hơn nghĩa là quyền cao hơn.
        if (member.getRole().ordinal() > minRole.ordinal()) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
    }
}
