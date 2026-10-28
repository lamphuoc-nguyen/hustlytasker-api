package xyz.hustlytasker.tenant.access.service;

import xyz.hustlytasker.tenant.access.dto.request.SetDelegationRequest;
import xyz.hustlytasker.tenant.access.dto.request.SetManagedProjectsRequest;
import xyz.hustlytasker.tenant.access.dto.request.SetMemberAccessRequest;
import xyz.hustlytasker.tenant.access.dto.response.MemberAccessResponse;
import xyz.hustlytasker.tenant.access.dto.response.MyAccessResponse;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.util.List;

/**
 * Reads and writes of member access (SPEC.md §3.1). Every guard lives here; the controller only maps routes.
 *
 * <p>Codes: 1103 for a caller who is not a member or lacks the role (generic, as everywhere); 1611 bad body; 1612 bad target;
 * 1613 a Supervisor beyond their delegation; 1614 a malformed delegation. Writes check the plan write lock and need an
 * ACTIVE workspace, and each one appends a {@code MemberAccessChange} row plus an audit line.
 */
public interface MemberAccessAdminService {

    MyAccessResponse myAccess(String callerUserId, String workspaceId);

    List<MemberAccessResponse> listMembers(String callerUserId, String workspaceId);

    MemberAccessResponse setGrant(String callerUserId, String workspaceId, String targetUserId, String permission,
                                  SetMemberAccessRequest request);

    MemberAccessResponse resetGrant(String callerUserId, String workspaceId, String targetUserId, String permission);

    MemberAccessResponse setManagedProjects(String callerUserId, String workspaceId, String targetUserId,
                                            SetManagedProjectsRequest request);

    MemberAccessResponse setDelegation(String callerUserId, String workspaceId, String targetUserId,
                                       SetDelegationRequest request);

    MemberAccessResponse revokeDelegation(String callerUserId, String workspaceId, String targetUserId);

    /**
     * Role-change hook (SPEC.md §2.1.4), called inside {@code WorkspaceServiceImpl.changeMemberRole}'s transaction. Becoming
     * a MEMBER revokes the person's active delegation and clears their managed projects; the delegated rows they issued stop
     * applying by themselves (rule 4). Becoming ADMIN or OWNER keeps every row.
     */
    void onRoleChanged(String actorUserId, String workspaceId, String targetUserId, WorkspaceRole newRole);
}
