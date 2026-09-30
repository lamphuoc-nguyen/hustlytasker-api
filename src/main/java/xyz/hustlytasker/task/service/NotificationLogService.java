package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.response.NotificationLogResponse;

import java.time.LocalDateTime;

/** The workspace's Notification log (Timeliner's top-bar "Notification log"). Workspace admins only. */
public interface NotificationLogService {

    /** Up to {@code limit} entries older than {@code before} (null = from now), invitations included on the first page. */
    NotificationLogResponse log(String callerUserId, String workspaceId, LocalDateTime before, int limit);
}
