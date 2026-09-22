package xyz.hustlytasker.task.service;

/**
 * VX-E03 — the task half of the ready-made example project: two folders and five tasks showing the three task kinds
 * (media, a document, a parent deliverable with several outputs). {@code crm} creates the example brand and campaign,
 * then calls this; the tasks are ordinary tasks from then on.
 */
public interface SampleTaskService {

    /**
     * Seeds {@code campaignId} (a client of the workspace's agency) in {@code workspaceId}. The tasks go to the caller
     * when they are a member of the workspace, so the board shows real statuses; otherwise they wait for an assignee.
     * No due dates — reminders and "overdue" must never fire for example work. Workspace ADMIN.
     */
    void seed(String callerUserId, String workspaceId, Integer campaignId);
}
