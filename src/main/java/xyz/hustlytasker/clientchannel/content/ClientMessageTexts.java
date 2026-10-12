package xyz.hustlytasker.clientchannel.content;

import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * W5-C — the English client copy of every {@link ClientMessageKind}, for one recipient (status automation v2 §11 client
 * rows, owner LANGUAGE rule 2026-10-04). Pure: no I/O, no Spring.
 *
 * <p>What a client may read, and nothing else: the task title, who the message speaks for, a CLIENT label (whitelisted —
 * {@link #safeClientLabel}: an internal status string passed by mistake is dropped, never printed), the link, and a time in
 * Vietnam time ("04 Oct 2026, 14:35"). No wages, no internal comments, no file names.
 *
 * <p>WhatsApp templates (must be created and approved in Meta with these ordered body parameters; the owner's task):
 * <pre>
 *   velox_client_invite             {{1}} name, {{2}} agency, {{3}} task, {{4}} link
 *   velox_ready_for_review          {{1}} name, {{2}} agency, {{3}} task, {{4}} link
 *   velox_feedback_received         {{1}} name, {{2}} agency, {{3}} task, {{4}} link
 *   velox_feedback_sent_to_team     {{1}} name, {{2}} task, {{3}} time (Vietnam), {{4}} link
 *   velox_approval_recorded         {{1}} name, {{2}} task, {{3}} agency, {{4}} link
 *   velox_revised_pending_approval  {{1}} name, {{2}} task           (no link: a status update, not a review CTA)
 *   velox_task_completed            {{1}} name, {{2}} task, {{3}} agency, {{4}} link
 * </pre>
 */
public final class ClientMessageTexts {

    public static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", Locale.ENGLISH);
    private static final String FALLBACK_SPEAKER = "Your production team";
    private static final String FALLBACK_TASK = "your project";

    /** Every label {@link TaskStatusCatalog#clientLabel} can return — the only status words a client may see. */
    private static final Set<String> CLIENT_LABELS = Set.of(
            TaskStatusCatalog.CLIENT_LABEL_IN_PRODUCTION,
            TaskStatusCatalog.CLIENT_LABEL_RECEIVED,
            TaskStatusCatalog.CLIENT_LABEL_IN_PROGRESS,
            TaskStatusCatalog.CLIENT_LABEL_IN_REVISION,
            TaskStatusCatalog.CLIENT_LABEL_READY_FOR_REVIEW,
            TaskStatusCatalog.CLIENT_LABEL_REVISING,
            TaskStatusCatalog.CLIENT_LABEL_IN_REVIEW,
            TaskStatusCatalog.CLIENT_LABEL_COMPLETED,
            TaskStatusCatalog.CLIENT_LABEL_CLOSED);

    private ClientMessageTexts() {
    }

    /**
     * One message, rendered for every channel.
     *
     * @param subject        email subject (one line)
     * @param paragraphs     email body, plain text — the email sender escapes it
     * @param actionLabel    the email's button text; {@code null} when there is no link
     * @param actionUrl      the link (personal link first); {@code null} when there is none
     * @param footnote       small print under the button, optional
     * @param slackText      Slack mrkdwn text, user text escaped, link as {@code <url|label>}
     * @param whatsappParams the template's ordered body parameters; empty when a required one is missing
     */
    public record Rendered(String subject, List<String> paragraphs, String actionLabel, String actionUrl,
                           String footnote, String slackText, List<String> whatsappParams) {
    }

    /** Vietnam time in the owner's English format: {@code 04 Oct 2026, 14:35}. */
    public static String vietnamTime(Instant at) {
        return at == null ? null : WHEN.format(at.atZone(VIETNAM));
    }

    /** The label if it is a client label, else {@code null} (logged by the caller) — never an internal status string. */
    public static String safeClientLabel(String label) {
        return label != null && CLIENT_LABELS.contains(label) ? label : null;
    }

    public static Rendered render(ClientMessage message, ClientRecipient recipient, String speaker) {
        String who = blank(speaker) ? FALLBACK_SPEAKER : oneLine(speaker);
        String task = blank(message.taskTitle()) ? FALLBACK_TASK : oneLine(message.taskTitle());
        String quoted = "\"" + task + "\"";
        String name = recipient == null || blank(recipient.name()) ? null : oneLine(recipient.name());
        String greeting = name == null ? "Hello," : "Hi " + name + ",";
        String link = recipient != null && !blank(recipient.personalLink()) ? recipient.personalLink()
                : blank(message.link()) ? null : message.link();
        String label = safeClientLabel(message.clientLabel());
        String status = label == null ? null : "Status: " + label;
        String when = vietnamTime(message.at());
        String waName = name == null ? "there" : name;

        return switch (message.kind()) {
            case INVITE -> new Rendered(
                    who + " invited you to review " + quoted,
                    paragraphs(greeting,
                            who + " invited you to review " + quoted + ".",
                            "Your personal link opens the review page directly — no account or sign-up needed. "
                                    + "If nothing is ready to review yet, we'll message you as soon as it is."),
                    link == null ? null : "Open the review", link,
                    "This link is personal to you — please don't forward it.",
                    slack(who + " invited you to review " + quoted + ".", link, "Open the review"),
                    params(waName, who, task, link));
            case READY_FOR_REVIEW -> new Rendered(
                    quoted + " is ready for your review",
                    paragraphs(greeting, who + " shared a new version of " + quoted + " with you.", status,
                            "Open it to approve or request changes."),
                    link == null ? null : "Review now", link, null,
                    slack(quoted + " is ready for your review.", link, "Review now"),
                    params(waName, who, task, link));
            case FEEDBACK_RECEIVED -> new Rendered(
                    "We received your feedback on " + quoted,
                    paragraphs(greeting,
                            "Thank you — " + who + " received your requested changes on " + quoted + ".",
                            "We'll message you when the revised version is ready."),
                    link == null ? null : "Open the review", link, null,
                    slack(who + " received your requested changes on " + quoted + ".", link, "Open the review"),
                    params(waName, who, task, link));
            case FEEDBACK_SENT_TO_TEAM -> new Rendered(
                    "Your notes on " + quoted + " were sent to the team",
                    paragraphs(greeting,
                            when == null
                                    ? "Your notes on " + quoted + " were sent to the team."
                                    : "Your notes on " + quoted + " were sent to the team on " + when + " (Vietnam time).",
                            "We'll message you when the revised version is ready."),
                    link == null ? null : "Open the review", link, null,
                    slack(when == null
                                    ? "Your notes on " + quoted + " were sent to the team."
                                    : "Your notes on " + quoted + " were sent to the team on " + when + " (Vietnam time).",
                            link, "Open the review"),
                    params(waName, task, when, link));
            case APPROVAL_RECORDED -> new Rendered(
                    "Your approval of " + quoted + " is recorded",
                    paragraphs(greeting,
                            "Thank you — we recorded your approval of " + quoted + ".",
                            who + " will finish it up and let you know when it is complete."),
                    link == null ? null : "Open the review", link, null,
                    slack("We recorded your approval of " + quoted + ". " + who + " will let you know when it is complete.",
                            link, "Open the review"),
                    params(waName, task, who, link));
            // A status update, never a review invitation (R5): at A7 the team is checking the revision ("In review"); the
            // client's link was revoked by the new cut (V7) or still shows the cut they asked to change, and the revision
            // reaches them with its own READY_FOR_REVIEW once the manager sends it again (A7 -> A5). So no button, no link.
            case REVISED_PENDING_APPROVAL -> new Rendered(
                    quoted + ": revised, pending final approval",
                    paragraphs(greeting,
                            quoted + " has been revised based on your feedback. Our team is giving it a final check; "
                                    + "we'll send it to you for approval shortly.",
                            status),
                    null, null, null,
                    slack(quoted + " has been revised based on your feedback. Our team is giving it a final check; "
                            + "we'll send it to you for approval shortly.", null, null),
                    params(waName, task));
            case COMPLETED -> new Rendered(
                    quoted + " is complete",
                    paragraphs(greeting, quoted + " is complete.", status, "Thank you for working with " + who + "."),
                    link == null ? null : "Open the review", link, null,
                    slack(quoted + " is complete. Thank you for working with " + who + ".", link, "Open the review"),
                    params(waName, task, who, link));
        };
    }

    private static List<String> paragraphs(String... lines) {
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            if (!blank(line)) {
                out.add(line);
            }
        }
        return List.copyOf(out);
    }

    /** A template parameter can never be empty (Meta rejects it): a missing one empties the list, i.e. no WhatsApp. */
    private static List<String> params(String... values) {
        List<String> out = new ArrayList<>();
        for (String value : values) {
            if (blank(value)) {
                return List.of();
            }
            out.add(value);
        }
        return List.copyOf(out);
    }

    private static String slack(String text, String link, String label) {
        String escaped = slackEscape(text);
        return link == null ? escaped : escaped + " <" + link + "|" + label + ">";
    }

    /** Slack mrkdwn control characters in user text (a task title) — the three Slack documents. */
    static String slackEscape(String raw) {
        return raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** User text (task title, names) on one line: no header injection in a subject, no broken Slack/WhatsApp text. */
    static String oneLine(String raw) {
        return raw.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]", " ").replaceAll("\\s+", " ").trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
