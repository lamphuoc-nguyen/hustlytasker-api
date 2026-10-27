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
            /**
             * QA S6 (BUG-S6-006) — who the entry went to, named here rather than left to the page.
             *
             * <p>The page used to resolve every name from the folder's member list and call whoever was missing
             * "A former member". An invitation goes to someone who is NOT a member yet, so a person who had never
             * joined was labelled as having left, and the log's search — which searches that same label — could not
             * find them by username. Null only when the id no longer resolves to an account.
             */
            String recipientName,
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
