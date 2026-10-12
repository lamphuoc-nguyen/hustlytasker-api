package xyz.hustlytasker.task.util;

import lombok.Builder;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SwitchCode;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger;

/**
 * Spec v2 §14 — what {@link TaskStatusRecorder} writes as one history row: from → to, what set it off, which switch, who,
 * and the cut/version involved. One value object for every path (menu, drag, bulk, AI, cron, client, automation), so a
 * new path cannot forget a field the others fill.
 *
 * @param taskId       required
 * @param from         status before (null only for a task's first row, e.g. a rollover copy)
 * @param to           status after — for a skip, the status the automation meant to move to; required
 * @param trigger      what set it off; null is recorded as {@link Trigger#OTHER}
 * @param switchCode   the switch behind an automatic move, {@link SwitchCode#ALWAYS_ON}, or null for a manual one
 * @param actorType    null is derived: a user id ⇒ USER, a guest session ⇒ CLIENT, neither ⇒ SYSTEM
 * @param actorUserId  the staff member (or, for AI, the token's owner; for an automation, the person whose action set it off)
 * @param guestSessionId the client's guest session on {@code /r/}, if any
 * @param actorName    snapshot — required in practice for clients (their self-declared name), optional otherwise
 * @param actorEmail   snapshot, as above
 * @param source       the legacy V7 column; null is derived from {@code actorType} (see {@link TaskStatusRecorder})
 * @param reason       free text for humans (e.g. the automation's setting name, kept from VX-E06)
 * @param skipReason   ignored by {@link TaskStatusRecorder#changed}; {@link TaskStatusRecorder#skipped} takes it as an argument
 * @param eventKey     R8 identity of the triggering event (a versionId, a deadline...) — only used to de-duplicate skip rows
 */
@Builder(toBuilder = true)
public record TaskStatusChange(
        String taskId,
        String from,
        String to,
        Trigger trigger,
        SwitchCode switchCode,
        ActorType actorType,
        String actorUserId,
        String guestSessionId,
        String actorName,
        String actorEmail,
        TaskStatusHistory.Source source,
        String reason,
        SkipReason skipReason,
        String assetId,
        String versionId,
        Integer versionNumber,
        String eventKey
) {
}
