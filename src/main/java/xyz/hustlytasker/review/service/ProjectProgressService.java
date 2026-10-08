package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.response.ProjectProgressResponse;

/** VX-E10 — a project's progress figure (see {@link ProjectProgressResponse} for the formula). Workspace MEMBER+. */
public interface ProjectProgressService {

    ProjectProgressResponse progress(String callerUserId, String workspaceId, Integer clientId);
}
