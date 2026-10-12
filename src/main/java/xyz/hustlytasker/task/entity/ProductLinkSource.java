package xyz.hustlytasker.task.entity;

/**
 * Spec v2 §9.4 (V69) — who wrote the task's current delivery link ({@code Task.productLink}). The send fills the link
 * "only when it is empty or an old review link — never over a link a MANAGER typed"; the editor's own "submit by link"
 * (guided Submit, the In progress → Revision delivery) is their internal submission, not a delivery to the client, so the
 * send replaces it with the review link and the client portal never shows it.
 *
 * <p>Null (rows from before V69) reads as "not typed by a manager": the send replaces it, as every send did before W3.
 */
public enum ProductLinkSource {
    /** An admin or owner typed it (status menu, MCP, or their own Submit). Kept by the send; shown to the client. */
    MANAGER,
    /** The task's editor submitted it (guided Submit, a status move with a link). Internal: replaced by the send. */
    EDITOR,
    /** The send wrote the task's review link ({@code /r/<slug>}). */
    REVIEW_LINK
}
