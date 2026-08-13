package xyz.hustlytasker.tenant.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

/**
 * D3: shared guard used by role-change (D1), remove (D2), and leave (D4) — blocks the operation
 * when {@code member} is the sole remaining OWNER of their Workspace, forcing an ownership
 * transfer first. A no-op for any member whose current role isn't OWNER.
 */
@Component
@RequiredArgsConstructor
public class WorkspaceMemberGuard {

    private final WorkspaceMemberRepository workspaceMemberRepository;

    public void ensureNotLastOwner(WorkspaceMember member) {
        if (member.getRole() != WorkspaceRole.OWNER) {
            return;
        }
        long ownerCount = workspaceMemberRepository.countByWorkspaceIdAndRole(member.getWorkspaceId(), WorkspaceRole.OWNER);
        if (ownerCount <= 1) {
            throw new AppException(ErrorCode.WORKSPACE_LAST_OWNER);
        }
    }
}
