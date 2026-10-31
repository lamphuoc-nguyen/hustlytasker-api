package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.response.AssignableOutsiderResponse;
import xyz.hustlytasker.tenant.entity.Workspace;

import java.util.List;

/**
 * Who a folder's task can be assigned to (owner decision 2026-10-31): its members, and any active member of its agency, who
 * joins the folder as Editor with the assignment. Everyone who can assign here can already add that person directly (a folder
 * invite for someone in the agency is a direct add), and no seat is spent: seats belong to the agency.
 */
public interface FolderAssigneeService {

    /** An active agency member: staff on the Profile (not a CLIENT), on an account that is not locked. Reads only. */
    boolean canJoin(String userId, String profileId);

    /**
     * Adds an outsider to the folder as an {@code assignedOnly} Editor, in the caller's transaction, so a refused or failed
     * assignment adds nobody. A member is left untouched. Refuses 1131 when the person cannot join after all.
     */
    void addIfOutsider(String callerId, String userId, Workspace workspace);

    /** Folder ADMIN+ (1103): the active agency members outside this folder, sorted by name. */
    List<AssignableOutsiderResponse> outsiders(String callerId, String workspaceId);
}
