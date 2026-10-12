package xyz.hustlytasker.clientchannel;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.content.ClientMessageTexts;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * W5-C §11 client rows — the English copy of every client message kind: English only, client labels only (an internal
 * Vietnamese status string never reaches a client), Vietnam time, the personal link first.
 */
class ClientMessageTextsTest {

    private static final String LINK = "https://hustlytasker.xyz/r/i/abcDEF123";
    private static final ClientRecipient ANNA = ClientRecipient.builder().contactId("c1").name("Anna")
            .email("anna@client.example").channels(Set.of(ClientChannel.EMAIL)).personalLink(LINK)
            .unsubscribeUrl("https://hustlytasker.xyz/r/contact-unsubscribe?token=t").build();

    private static ClientMessage message(ClientMessageKind kind) {
        return ClientMessage.builder().kind(kind).workspaceId("ws").taskId("t1").taskTitle("Spring teaser")
                .clientLabel(TaskStatusCatalog.clientLabel(TaskStatusCatalog.REVIEW_A5))
                .link("https://hustlytasker.xyz/r/slug-fallback")
                .at(Instant.parse("2026-10-04T07:35:00Z"))
                .eventKey("e").build();
    }

    /** Every internal (Vietnamese) status name of the catalog. */
    private static List<String> internalStatuses() throws IllegalAccessException {
        List<String> out = new ArrayList<>();
        for (Field f : TaskStatusCatalog.class.getFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == String.class && !f.getName().startsWith("CLIENT_LABEL")) {
                out.add((String) f.get(null));
            }
        }
        return out;
    }

    @Test
    void everyKind_isEnglish_withThePersonalLink_andNoInternalStatus() throws Exception {
        List<String> internal = internalStatuses();
        assertFalse(internal.isEmpty());
        for (ClientMessageKind kind : ClientMessageKind.values()) {
            ClientMessageTexts.Rendered r = ClientMessageTexts.render(message(kind), ANNA, "Northstar Studio");
            String all = r.subject() + "\n" + String.join("\n", r.paragraphs()) + "\n" + r.slackText() + "\n"
                    + String.join("|", r.whatsappParams()) + "\n" + r.footnote();
            assertTrue(r.subject().contains("Spring teaser"), kind + ": " + r.subject());
            assertFalse(r.whatsappParams().isEmpty(), kind + ": every template parameter present");
            if (kind == ClientMessageKind.REVISED_PENDING_APPROVAL) {
                // W5 review fix: a status update without any link (see revisedPendingApproval_matchesAC37_andInvitesNoReview).
                assertNull(r.actionUrl(), kind.name());
                assertFalse(all.contains(LINK), kind + ": " + all);
            } else {
                assertEquals(LINK, r.actionUrl(), kind + ": the personal link wins over the message link");
                assertTrue(r.slackText().contains("<" + LINK + "|"), kind + ": " + r.slackText());
                assertTrue(r.whatsappParams().contains(LINK), kind + ": the link is a template parameter");
            }
            assertEquals("Hi Anna,", r.paragraphs().getFirst(), kind.name());
            for (String status : internal) {
                if (status.length() > 3) { // skip tiny codes like "A5" that also appear inside words
                    assertFalse(all.contains(status), kind + " leaks internal status '" + status + "': " + all);
                }
            }
            // Plain ASCII apart from the dash: no Vietnamese diacritics anywhere in the copy.
            assertTrue(all.chars().allMatch(c -> c < 0x80 || c == '—'), kind + " not English: " + all);
        }
    }

    @Test
    void invite_namesTheAgencyAndTheTask() {
        ClientMessageTexts.Rendered r = ClientMessageTexts.render(message(ClientMessageKind.INVITE), ANNA, "Northstar Studio");
        assertEquals("Northstar Studio invited you to review \"Spring teaser\"", r.subject());
        assertEquals(List.of("Anna", "Northstar Studio", "Spring teaser", LINK), r.whatsappParams());
        assertEquals("Open the review", r.actionLabel());
    }

    @Test
    void readyForReview_printsTheClientLabel() {
        ClientMessageTexts.Rendered r = ClientMessageTexts.render(message(ClientMessageKind.READY_FOR_REVIEW), ANNA, "N");
        assertTrue(r.paragraphs().contains("Status: Ready for your review"), r.paragraphs().toString());
    }

    @Test
    void anInternalStatusPassedAsLabel_isDropped_neverPrinted() {
        ClientMessage leaky = message(ClientMessageKind.READY_FOR_REVIEW).toBuilder()
                .clientLabel(TaskStatusCatalog.REVIEW_A5).build();
        ClientMessageTexts.Rendered r = ClientMessageTexts.render(leaky, ANNA, "N");
        assertTrue(r.paragraphs().stream().noneMatch(p -> p.startsWith("Status:")), r.paragraphs().toString());
        assertNull(ClientMessageTexts.safeClientLabel(TaskStatusCatalog.REVIEW_A5));
        assertNull(ClientMessageTexts.safeClientLabel(TaskStatusCatalog.COMPLETED));
        assertEquals("Completed", ClientMessageTexts.safeClientLabel(TaskStatusCatalog.CLIENT_LABEL_COMPLETED));
    }

    @Test
    void t2Variant_saysWhenTheNotesWentToTheTeam_inVietnamTime() {
        // 07:35 UTC = 14:35 in Ho Chi Minh City (AC31's "14:35").
        ClientMessageTexts.Rendered r = ClientMessageTexts.render(message(ClientMessageKind.FEEDBACK_SENT_TO_TEAM), ANNA, "N");
        assertTrue(r.paragraphs().contains(
                        "Your notes on \"Spring teaser\" were sent to the team on 04 Oct 2026, 14:35 (Vietnam time)."),
                r.paragraphs().toString());
        assertEquals("04 Oct 2026, 14:35", r.whatsappParams().get(2));
    }

    /**
     * AC37 / 11-10 (W5 review fix): a status update, never a review CTA — at A7 the client link was revoked by the new cut
     * (V7) or still shows the cut they asked to change (R5); the revision reaches them with READY_FOR_REVIEW on re-send.
     */
    @Test
    void revisedPendingApproval_matchesAC37_andInvitesNoReview() {
        ClientMessageTexts.Rendered r = ClientMessageTexts.render(message(ClientMessageKind.REVISED_PENDING_APPROVAL), ANNA, "N");
        assertEquals("\"Spring teaser\": revised, pending final approval", r.subject());
        assertTrue(r.paragraphs().contains("\"Spring teaser\" has been revised based on your feedback. Our team is giving "
                + "it a final check; we'll send it to you for approval shortly."), r.paragraphs().toString());
        assertNull(r.actionLabel());
        assertNull(r.actionUrl(), "no link, not even the personal link: there is nothing new to review yet");
        assertFalse(r.slackText().contains("<http"), r.slackText());
        assertEquals(List.of("Anna", "Spring teaser"), r.whatsappParams(), "velox_revised_pending_approval: name, task");
    }

    @Test
    void noPersonalLink_fallsBackToTheMessageLink_andNoLinkAtAll_meansNoButtonAndNoWhatsapp() {
        ClientRecipient bare = ClientRecipient.emailOnly("Guest", "g@x.example", null, "u");
        ClientMessageTexts.Rendered withFallback = ClientMessageTexts.render(message(ClientMessageKind.COMPLETED), bare, "N");
        assertEquals("https://hustlytasker.xyz/r/slug-fallback", withFallback.actionUrl());

        ClientMessage noLink = message(ClientMessageKind.COMPLETED).toBuilder().link(null).build();
        ClientMessageTexts.Rendered none = ClientMessageTexts.render(noLink, bare, "N");
        assertNull(none.actionUrl());
        assertNull(none.actionLabel());
        assertTrue(none.whatsappParams().isEmpty());
    }

    @Test
    void userText_isKeptOnOneLine_andEscapedForSlack() {
        ClientMessage tricky = message(ClientMessageKind.READY_FOR_REVIEW).toBuilder()
                .taskTitle("Cut <b>1</b>\r\nBcc: x@y.z").build();
        ClientMessageTexts.Rendered r = ClientMessageTexts.render(tricky, ANNA, "A & B");
        assertFalse(r.subject().contains("\n") || r.subject().contains("\r"), r.subject());
        assertTrue(r.slackText().contains("Cut &lt;b&gt;1&lt;/b&gt; Bcc: x@y.z"), r.slackText());
    }
}
