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

        if (!member.getRole().isAtLeast(minRole)) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
    }
}
