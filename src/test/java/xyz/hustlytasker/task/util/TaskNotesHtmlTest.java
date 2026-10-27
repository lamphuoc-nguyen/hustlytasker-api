package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rich-text audit #6 and #12: plain text written outside the editor keeps its lines and links once read as HTML. */
class TaskNotesHtmlTest {

    @Test
    void plainTextKeepsItsLinesAndIsEscaped() {
        assertEquals("<div>Font: Neometric</div><div><br></div><div>White &amp; bold &lt;b</div>",
                TaskNotesHtml.fromPlainOrHtml("Font: Neometric\n\nWhite & bold <b"));
    }

    @Test
    void htmlIsKeptAsSent() {
        String html = "<div><b>Hook</b></div><ul><li>one</li></ul>";
        assertEquals(html, TaskNotesHtml.fromPlainOrHtml(html));
        assertTrue(TaskNotesHtml.looksLikeHtml(html));
        assertFalse(TaskNotesHtml.looksLikeHtml("3 < 5 and 7 > 2"));
    }

    @Test
    void nullAndEmptyStayAsTheyAre() {
        assertNull(TaskNotesHtml.fromPlainOrHtml(null));
        assertEquals("", TaskNotesHtml.fromPlainOrHtml(""));
        assertEquals("", TaskNotesHtml.escapedTextToHtml("   "));
    }

    @Test
    void addressesBecomeLinksWithoutTrailingPunctuationOrQuotes() {
        assertEquals("<div>See <a href=\"https://f.io/qL8fh-41\">https://f.io/qL8fh-41</a>.</div>",
                TaskNotesHtml.escapedTextToHtml("See https://f.io/qL8fh-41."));
        assertEquals("<div>&quot;<a href=\"https://x.example/a?b=1&amp;c=2\">https://x.example/a?b=1&amp;c=2</a>&quot;</div>",
                TaskNotesHtml.escapedTextToHtml("&quot;https://x.example/a?b=1&amp;c=2&quot;"));
    }
}
