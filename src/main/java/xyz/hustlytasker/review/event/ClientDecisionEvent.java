package xyz.hustlytasker.review.event;

import java.time.Instant;
import java.util.List;

/**
 * Status automation v2 §11 rows "Khách yêu cầu sửa" / "Khách duyệt" (W5-A) — the client decided on the review link
 * ({@code /r/}), or T2 decided for them after 30 quiet minutes. ONE event per decision, published in the deciding
 * transaction after the task's state changed (listeners run after commit). The staff notices are already sent by the
 * publishers; this event is for the client messages (W5-D: "we received your notes", "approval recorded").
 *
 * <p>Not durable (a plain {@code @TransactionalEventListener} target): a lost confirmation email is logged, never retried
 * forever. The task-sync backup is a different event ({@link GuestDecisionRecordedEvent}, durable).
 *
 * <p>Published for: a decision on the head cut that changed it (Request changes / Approve), a repeated Request changes on
 * the head WITH a new note (AC11 — {@code eventKey} is then the note), a decision on an older cut ({@code head = false}:
 * recorded on the cut only, the task did not follow), and the T2 reopen ({@link Source#CLIENT_SILENCE}: every client
 * whose comments made up the window). Not for a double click without a note — nothing happened.
 *
 * @param clients          who the client was — the guest session(s) and the name/email it carries (a contact's personal
 *                         link opens a session in the contact's name; W5-C maps a session back to its contact)
 * @param shareLinkId      the link the decision came through
 * @param noteCommentId    the client's note, saved as a comment (null when none)
 * @param eventKey         the decision's identity — the R8 key for "one message per client per decision": the decision's
 *                         activity id, {@code note:<commentId>} for a repeated request, the window's last comment for T2
 * @param taskStatusBefore the task's status before the decision; {@code taskStatusAfter} after it (equal when it stayed)
 * @param taskClosed       Hoàn tất / Đã huỷ / archived — the note is kept, nothing moved (R1, AC17)
 * @param decidedAt        when (T2: when the window fired)
 */
public record ClientDecisionEvent(String workspaceId, String taskId, String assetId, String versionId,
                                  Integer versionNumber, Decision decision, Source source, List<Client> clients,
                                  String shareLinkId, String noteCommentId, String eventKey, boolean head,
                                  String taskStatusBefore, String taskStatusAfter, boolean taskClosed,
                                  Instant decidedAt) {

    public enum Decision { CHANGES_REQUESTED, APPROVED }

    public enum Source {
        /** The client pressed the button on the review link. */
        REVIEW_LINK,
        /** T2: the client left comments and pressed nothing for 30 minutes. */
        CLIENT_SILENCE
    }

    /** One client as the review link knows them: the guest session and the identity it carries. */
    public record Client(String guestSessionId, String name, String email) {
    }
}
