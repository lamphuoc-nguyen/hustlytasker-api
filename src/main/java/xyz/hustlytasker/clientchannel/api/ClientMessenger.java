package xyz.hustlytasker.clientchannel.api;

import java.util.Collection;

/**
 * W5-C — sends one client message to its recipients, each on every channel they may be reached on.
 *
 * <p>Guarantees, for every caller:
 * <ul>
 *   <li><b>At most one message per person per channel per event</b> ({@link ClientMessage#eventKey()}): the delivery log
 *       row is claimed before the channel is called, so a repeated event, a retried listener or two instances racing
 *       still send once. Two recipients with the same email in one call get one email.</li>
 *   <li><b>Never throws</b> (spec §15): a channel failure is logged and recorded as {@code FAILED}; a channel that cannot
 *       carry the message (no template, no unsubscribe link) is {@code SKIPPED}. The business action is never affected.</li>
 *   <li><b>Nothing reaches a real person from local runs or tests</b>: email follows {@code app.email.mock}, WhatsApp and
 *       Slack follow {@code app.client-channels.*.mock} (always on in the local profile, which every test runs) and are
 *       recorded {@code MOCKED}.</li>
 *   <li>English client copy only, client labels only (see {@link ClientMessage}).</li>
 * </ul>
 */
public interface ClientMessenger {

    /**
     * Delivers now, on the calling thread (channels have short timeouts), recording each delivery in its own
     * transaction. Call it AFTER the business transaction committed — from an {@code AFTER_COMMIT} listener, an
     * {@code @ApplicationModuleListener}, or a {@code TransactionSynchronization#afterCommit}.
     */
    void send(ClientMessage message, Collection<ClientRecipient> recipients);

    /**
     * Same as {@link #send}, deferred until the current transaction commits (dropped if it rolls back); immediate when no
     * transaction is active. Do NOT call it from inside another {@code afterCommit} callback — a synchronization
     * registered there never runs; use {@link #send} there.
     */
    void sendAfterCommit(ClientMessage message, Collection<ClientRecipient> recipients);
}
