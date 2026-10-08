package xyz.hustlytasker.review.portal;

import java.util.Map;
import java.util.Set;

/**
 * VX-R02 — the agency's client download policy, for the portal's Files tab. {@code review} owns the rule (it reads the
 * versions' approval state); {@code portal} asks it which of the versions it is about to list may actually be taken.
 */
public interface ClientDownloadAccess {

    /**
     * @param versionIdToTaskId the candidate versions and the task each belongs to (a null task id means no task, which
     *                          under an agency policy is never downloadable by a client)
     * @return the subset the client may download right now
     */
    Set<String> downloadableVersions(String workspaceId, Map<String, String> versionIdToTaskId);
}
