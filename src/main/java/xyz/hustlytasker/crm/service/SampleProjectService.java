package xyz.hustlytasker.crm.service;

import xyz.hustlytasker.crm.dto.response.SampleProjectResponse;

/**
 * VX-E03 — "Project with sample deliverables": a ready-made example brand (Northstar Studio) with a campaign
 * (September campaign), its brief, two folders and tasks of every kind. Optional — creating a real brand never needs it.
 * One per agency: asking again while the example is still there returns it. It is removed like any brand (to Trash).
 */
public interface SampleProjectService {

    SampleProjectResponse createSample(String callerUserId, String workspaceId);
}
