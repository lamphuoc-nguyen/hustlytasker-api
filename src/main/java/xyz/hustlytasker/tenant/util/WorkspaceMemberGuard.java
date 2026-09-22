package xyz.hustlytasker.tenant.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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

    /** OC D2 (N55): đối xứng cấp Workspace của {@link ProfileMemberGuard#ownersLockKey} — xem chú thích ở đó. */
    public static String ownersLockKey(String workspaceId) {
        return "tenant:workspace-owners:" + workspaceId;
    }

    /**
     * Audit 2026-09-12: đối xứng cấp Workspace của {@link ProfileMemberGuard#ensureCanActOn} — chặn caller đổi role
     * hoặc gỡ thành viên có quyền CAO HƠN HẲN mình (điển hình: ADMIN đụng OWNER). Trước bản vá, D1/D2 chỉ đòi caller
     * ADMIN+ nên một ADMIN hạ/gỡ được OWNER khi workspace có từ hai OWNER.
     *
     * <p>"Cao hơn hẳn", không phải "cao hơn hoặc bằng" — cùng lý do bên Profile: OWNER phải còn thao tác được lên
     * OWNER khác, nếu không {@link #ensureNotLastOwner} thành code chết.
     */
    public void ensureCanActOn(WorkspaceMember caller, WorkspaceMember target) {
        if (target.getRole().outranks(caller.getRole())) {
            throw new AppException(ErrorCode.WORKSPACE_TARGET_OUTRANKS_CALLER);
        }
    }

    /**
     * OC D2 (N55): đếm DƯỚI {@code pg_advisory_xact_lock} theo workspace — lý do và hợp đồng transaction y như
     * {@link ProfileMemberGuard#ensureNotLastOwner}. Thứ tự khoá cố định (gỡ khỏi profile: khoá profile rồi tới từng workspace;
     * removeMember/leaveWorkspace/changeMemberRole: chỉ workspace) nên không có chu trình chờ.
     */
    public void ensureNotLastOwner(WorkspaceMember member) {
        if (member.getRole() != WorkspaceRole.OWNER) {
            return;
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("WorkspaceMemberGuard.ensureNotLastOwner phải chạy trong transaction (advisory lock theo transaction)");
        }
        workspaceMemberRepository.acquireOwnersLock(ownersLockKey(member.getWorkspaceId()));
        long ownerCount = workspaceMemberRepository.countByWorkspaceIdAndRole(member.getWorkspaceId(), WorkspaceRole.OWNER);
        if (ownerCount <= 1) {
            throw new AppException(ErrorCode.WORKSPACE_LAST_OWNER);
        }
    }
}
