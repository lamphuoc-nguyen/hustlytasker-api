package xyz.hustlytasker.portal.util;

import java.util.regex.Pattern;

import org.springframework.web.util.HtmlUtils;

import xyz.hustlytasker.portal.entity.ClientTaskRequest;
import xyz.hustlytasker.task.dto.request.BulkTaskLinks;
import xyz.hustlytasker.task.util.TaskNotesHtml;

/**
 * What an accepted client request carries into its new task (owner decision 2026-10-27, rich-text audit #6). Before this,
 * accept copied only the title, client and deadline, and everything else the client wrote stayed on the request.
 *
 * <p>Every text field of the request was HTML-escaped when the portal saved it ({@link PortalTextSanitizer}), so it is
 * already safe inside HTML: the notes block uses it as it is, and only the values that leave HTML (the link fields, which
 * hold plain addresses) are unescaped.
 */
public final class ClientRequestTaskContent {

    private static final Pattern SINGLE_URL = Pattern.compile("https?://\\S+");

    private ClientRequestTaskContent() {
    }

    /**
     * The task notes: a "From the client's request" block with each filled field under its own label, in the editor's
     * HTML. Null when the client wrote nothing beyond the title, so the task's notes stay empty.
     */
    public static String notesHtml(ClientTaskRequest request) {
        StringBuilder html = new StringBuilder();
        section(html, "Notes", request.getNotes());
        section(html, "Script", request.getScript());
        section(html, "Video list", request.getVideoList());
        section(html, "Video type", request.getDesiredType());
        section(html, "Raw footage", request.getRawFootage());
        section(html, "Files to collect", request.getCollectFile());
        section(html, "B-roll", request.getBRoll());
        section(html, "References", request.getRefs());
        section(html, "Submission folder", request.getSubmitFolder());
        if (html.isEmpty()) {
            return null;
        }
        return "<h2>From the client's request</h2>" + html;
    }

    /**
     * The task's link fields, filled only from request fields that hold exactly one web address (anything longer stays
     * in the notes block, where it is shown whole). Null when none does.
     */
    public static BulkTaskLinks links(ClientTaskRequest request) {
        String raw = singleUrl(request.getRawFootage());
        String broll = singleUrl(request.getBRoll());
        String submission = singleUrl(request.getSubmitFolder());
        String reference = singleUrl(request.getRefs());
        String script = singleUrl(request.getScript());
        if (raw == null && broll == null && submission == null && reference == null && script == null) {
            return null;
        }
        return BulkTaskLinks.builder()
                .linkRaw(raw)
                .linkBroll(broll)
                .submissionFolder(submission)
                .referenceLink(reference)
                .scriptLink(script)
                .build();
    }

    /** The unescaped address when an escaped request field is exactly one http(s) address, else null. */
    public static String singleUrl(String escaped) {
        if (escaped == null) {
            return null;
        }
        String value = HtmlUtils.htmlUnescape(escaped).trim();
        return SINGLE_URL.matcher(value).matches() ? value : null;
    }

    private static void section(StringBuilder html, String label, String escaped) {
        if (escaped == null || escaped.isBlank()) {
            return;
        }
        html.append("<div><b>").append(label).append("</b></div>").append(TaskNotesHtml.escapedTextToHtml(escaped.trim()));
    }
}
