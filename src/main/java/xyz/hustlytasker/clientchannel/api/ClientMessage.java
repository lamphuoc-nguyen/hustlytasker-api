package xyz.hustlytasker.clientchannel.api;

import lombok.Builder;

import java.time.Instant;

/**
 * W5-C — one client message, before it is addressed. The same message goes to every recipient of one event; what
 * differs per person (greeting, personal link, unsubscribe link) comes from {@link ClientRecipient}.
 *
 * <p><b>Only client-safe values go in here</b> (spec §4/§11/§12): the task title the agency typed, a client label from
 * {@code TaskStatusCatalog.clientLabel} (any other string is dropped by the renderer, so an internal Vietnamese status can
 * never reach a client), a link the client may open. Never wages, internal comments, raw files or internal statuses.
 *
 * @param kind             which message
 * @param workspaceId      the task's workspace — required (delivery log, agency brand)
 * @param taskId           the task the message is about (nullable for a message that is not about one task)
 * @param brandDisplayName who the message speaks for, e.g. the agency name; {@code null} = the messenger uses the
 *                         workspace's agency ({@code AgencyBrandService}), and "Your production team" when unknown
 * @param taskTitle        the task's title as the client knows it
 * @param clientLabel      {@code TaskStatusCatalog.clientLabel(status)}, optional
 * @param link             where to open the review when the recipient has no personal link (e.g. {@code /r/{slug}}),
 *                         optional — a recipient's {@link ClientRecipient#personalLink()} always wins
 * @param at               the moment the message is about, optional; printed in Vietnam time ("04 Oct 2026, 14:35").
 *                         Required by {@link ClientMessageKind#FEEDBACK_SENT_TO_TEAM}
 * @param eventKey         what makes two sends "the same event" — at most one message per person per channel per key
 *                         (e.g. {@code "client-invite:<inviteId>"}, {@code "ready:<taskId>:<sendId>"}). Required
 */
@Builder(toBuilder = true)
public record ClientMessage(
        ClientMessageKind kind,
        String workspaceId,
        String taskId,
        String brandDisplayName,
        String taskTitle,
        String clientLabel,
        String link,
        Instant at,
        String eventKey
) {
}
