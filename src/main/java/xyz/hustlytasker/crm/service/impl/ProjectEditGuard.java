package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.access.AccessPermission;
import xyz.hustlytasker.tenant.access.EffectiveAccess;
import xyz.hustlytasker.tenant.access.EffectiveAccessService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.Collection;

/**
 * Video review R3 (SPEC.md §3.3, decision D1, V02) — the single gate of every write to a project's Brief, Links and Client
 * contacts, which since owner answer Q1 = C belong to ONE workspace. Owner always edits; a Supervisor or Editor edits only
 * where the Owner (or a delegation) gave them {@code EDIT_BRIEF} / {@code EDIT_LINKS} / {@code EDIT_CONTACTS} covering the
 * project, in THIS workspace. Each key is separate: Brief rights do not open Links, Contacts, money or approvals.
 *
 * <p>Order: membership + the plan's workspace lock ({@code verifyAccess(MEMBER)}), then the agency plan's write lock, then
 * the grant. A refusal is the existing generic 1103 {@code WORKSPACE_ACCESS_DENIED}, so a project outside the grant reads
 * exactly like no right at all (nothing new to probe). The grant is resolved on every call (no cache), so a revocation
 * applies to the very next save.
 */
@Component
@RequiredArgsConstructor
public class ProjectEditGuard {

    /** The three D1 edits. */
    public enum EditKind {
        BRIEF(AccessPermission.EDIT_BRIEF),
        LINKS(AccessPermission.EDIT_LINKS),
        CONTACTS(AccessPermission.EDIT_CONTACTS);

        private final AccessPermission permission;

        EditKind(AccessPermission permission) {
            this.permission = permission;
        }

        public AccessPermission permission() {
            return permission;
        }
    }

    /** Who is writing, in which workspace / profile, with which role. */
    public record EditContext(String callerUserId, String workspaceId, String profileId, WorkspaceRole role) {
    }

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final EntitlementsService entitlementsService;
    private final EffectiveAccessService effectiveAccessService;

    /**
     * Refuses (1103) unless the caller may make a {@code kind} edit on every one of {@code clientIds} in this workspace.
     * {@code clientIds} are the records the write touches (a contact: its project, or its brand when it is brand-wide).
     */
    public EditContext requireEdit(String callerUserId, String workspaceId, EditKind kind, Collection<Integer> clientIds) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        String profileId = profileIdOf(workspaceId);
        entitlementsService.assertWriteAllowed(profileId);
        EffectiveAccess access = effectiveAccessService.effective(callerUserId, workspaceId);
        if (!access.isMember()) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
        if (!covers(access, kind, clientIds)) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
        return new EditContext(callerUserId, workspaceId, profileId, access.role());
    }

    /**
     * After {@link #requireEdit} on the path's project: the records the write really touches (a contact's own project, or
     * its brand when it is brand-wide; the project it is moved to) must be covered too. 1103 otherwise.
     */
    public void requireCovers(String callerUserId, String workspaceId, EditKind kind, Collection<Integer> clientIds) {
        EffectiveAccess access = effectiveAccessService.effective(callerUserId, workspaceId);
        if (!access.isMember() || !covers(access, kind, clientIds)) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
    }

    /** Same rule, without throwing and without the plan lock — for reads that an edit right also opens. */
    public boolean canEdit(String callerUserId, String workspaceId, EditKind kind, Integer clientId) {
        EffectiveAccess access = effectiveAccessService.effective(callerUserId, workspaceId);
        return access.isMember() && covers(access, kind, java.util.List.of(clientId));
    }

    private static boolean covers(EffectiveAccess access, EditKind kind, Collection<Integer> clientIds) {
        if (access.isOwner()) {
            return true;
        }
        if (clientIds == null || clientIds.isEmpty()) {
            return false;
        }
        for (Integer clientId : clientIds) {
            if (clientId == null || !access.covers(kind.permission(), clientId)) {
                return false;
            }
        }
        return true;
    }

    private String profileIdOf(String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        if (workspace.getProfileId() == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        return workspace.getProfileId();
    }
}
