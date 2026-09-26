package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.response.ProjectAccessResponse;

/** VX-R10 — the project's access check: what every member of the workspace may do here, answered by the real guards. */
public interface ProjectAccessService {

    /**
     * @param taskId optional — the task the per-task answers are computed for; without one those answers come back
     *               {@code NEEDS_TASK} rather than a guess.
     */
    ProjectAccessResponse access(String callerUserId, String workspaceId, Integer clientId, String taskId);
}
