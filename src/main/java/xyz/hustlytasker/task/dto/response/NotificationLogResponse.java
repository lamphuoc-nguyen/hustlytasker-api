package xyz.hustlytasker.task.dto.response;

import java.time.LocalDateTime;
import java.util.List;

/**
 * The workspace's Notification log — what went out to the team, newest first, and how it reached them.
 *
 * <p>An entry is a notification about one of the workspace's tasks ({@code source = NOTIFICATION}: in-app always,
 * email and push when they were sent) or an invitation to the workspace ({@code source = INVITATION}, by email, with where
 * it stands). People are user ids or an email address; the page names members from its own list.
 * {@code nextBefore} pages further back; null = nothing older.
 */
public record NotificationLogResponse(List<Entry> entries, LocalDateTime nextBefore) {

    public record Entry(
            String id,
            String source,
            String type,
            String title,
            String body,
            String recipientUserId,
            String recipientEmail,
            String taskId,
            String taskTitle,
            LocalDateTime createdAt,
            /** In-app: READ or UNREAD. Null for an invitation. */
            String inApp,
            /** EMAIL: SENT / NOT_SENT for a notification; the invitation's status (PENDING, ACCEPTED...) for an invite. */
            String email,
            LocalDateTime emailSentAt,
            /** PUSH: SENT, or null when no push went out. */
            String push
    ) {
    }
}
