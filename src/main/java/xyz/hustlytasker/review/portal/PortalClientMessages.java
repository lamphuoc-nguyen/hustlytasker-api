package xyz.hustlytasker.review.portal;

/**
 * Status automation v2 §11 (W5-D) — the client's confirmation of a decision taken in the CLIENT PORTAL ("we received your
 * feedback" / "your approval is recorded"). The portal owns its link and its verified notify email; {@code review} owns
 * who a client message goes to (the task's invited contacts, its subscribers, "a contact wins over a bare address") and
 * sends it. The portal's after-commit listener calls this port, so that rule lives in one place and {@code portal} needs
 * no edge to the client channels. {@code review} never reads {@code portal}: the edge stays one-way.
 */
public interface PortalClientMessages {

    /**
     * Sends the confirmation to the portal's client. Call it AFTER the decision committed. Never throws (§15): a message
     * that cannot be sent is logged, the decision stands.
     */
    void decisionRecorded(PortalDecision decision);

    /**
     * One portal decision, as the client message needs it — nothing internal (no status names, no feedback text).
     *
     * @param approved       Approve (true) or Request changes (false)
     * @param notifyEmail    the portal link's VERIFIED notify email, re-read after commit; {@code null} = nobody to tell
     * @param unsubscribeUrl the portal's notify-email unsubscribe page for that address (every client email carries one)
     * @param eventKey       the decision's identity — at most one message per person per channel per key
     */
    record PortalDecision(String workspaceId, String taskId, boolean approved, String notifyEmail, String unsubscribeUrl,
                          String eventKey) {
    }
}
