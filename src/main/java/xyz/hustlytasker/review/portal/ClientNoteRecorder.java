package xyz.hustlytasker.review.portal;

/**
 * UX core-flow B2 (V101) — keeps a client's portal "Request changes" note on the staff side, with the version the portal
 * showed the client for that task (the same lookup as {@link ClientDeliverableQuery}) and the date. {@code review} owns the
 * {@code TaskClientNote} table and implements this; {@code portal} calls it inside the decision's transaction, after its
 * CAS, every time it saves the note. Staff read the notes through {@code GET /api/v1/tasks/{taskId}/client-notes}; nothing
 * of it ever goes back to the portal.
 */
public interface ClientNoteRecorder {

    /**
     * Inserts one note row (source PORTAL), in the caller's transaction.
     *
     * @param workspaceId the task's workspace (the portal already resolved the task inside the link's scope)
     * @param taskId      the task the note is about
     * @param body        the sanitized note, exactly as saved on the task
     * @param authorLabel the portal link's client name, or null when unknown
     */
    void recordPortalNote(String workspaceId, String taskId, String body, String authorLabel);
}
