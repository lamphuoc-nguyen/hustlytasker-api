package xyz.hustlytasker.task.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.web.util.HtmlUtils;

/**
 * Task notes are rich text: the web's NotesEditor stores sanitized HTML and every view renders it as HTML. Text written
 * without the editor (an AI through MCP, a client's request) is plain text, and its line breaks vanish once it is read as
 * HTML. These helpers turn such text into the same small HTML the editor writes.
 */
public final class TaskNotesHtml {

    private static final Pattern TAG = Pattern.compile("<\\s*/?\\s*[a-zA-Z][^>]*>");
    // An address in ESCAPED text: it ends at whitespace or an escaped quote/bracket, and not on trailing punctuation.
    private static final Pattern URL = Pattern.compile("https?://(?:(?!&quot;|&#39;|&lt;|&gt;)[^\\s<>\"'])+(?<![.,;:!?)])");

    private TaskNotesHtml() {
    }

    /** True when {@code text} already holds HTML tags (so it came from the editor or a caller that writes HTML). */
    public static boolean looksLikeHtml(String text) {
        return text != null && TAG.matcher(text).find();
    }

    /**
     * Notes from a caller that may send plain text: HTML is kept as sent (the web sanitizes it when rendering); plain text
     * is escaped and its lines become {@code <div>}s, as the editor writes them. Null stays null.
     */
    public static String fromPlainOrHtml(String text) {
        if (text == null || text.isEmpty() || looksLikeHtml(text)) {
            return text;
        }
        return linesToHtml(HtmlUtils.htmlEscape(text, "UTF-8"));
    }

    /**
     * Text that is ALREADY HTML-escaped (the portal escapes client text when it is saved, see PortalTextSanitizer) as
     * editor HTML: one {@code <div>} per line, blank lines kept as {@code <br>}, and http(s) addresses made into links.
     */
    public static String escapedTextToHtml(String escaped) {
        if (escaped == null || escaped.isBlank()) {
            return "";
        }
        return linesToHtml(escaped);
    }

    private static String linesToHtml(String escaped) {
        StringBuilder html = new StringBuilder();
        for (String line : escaped.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            html.append("<div>").append(line.isBlank() ? "<br>" : linkify(line)).append("</div>");
        }
        return html.toString();
    }

    /** Links every http(s) address in an escaped line; {@code &amp;} inside an address stays escaped, as an href wants. */
    static String linkify(String escapedLine) {
        Matcher m = URL.matcher(escapedLine);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String url = m.group();
            m.appendReplacement(out, Matcher.quoteReplacement("<a href=\"" + url + "\">" + url + "</a>"));
        }
        m.appendTail(out);
        return out.toString();
    }
}
