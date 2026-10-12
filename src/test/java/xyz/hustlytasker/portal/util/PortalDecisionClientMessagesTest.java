package xyz.hustlytasker.portal.util;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.event.PortalDecisionNotificationEvent;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.review.portal.PortalClientMessages;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * W5-D, §11 rows 11-8 / 11-9 client column for the portal — the decision is confirmed at the portal link's VERIFIED notify
 * email (read again after commit: an address unsubscribed or changed since gets nothing), with the portal's unsubscribe
 * page; R1: a closed task's Request changes is confirmed too; a failure never escapes (§15).
 */
class PortalDecisionClientMessagesTest {

    private static final Instant AT = Instant.parse("2026-10-04T07:35:00Z");

    private final ClientShareLinkRepository links = mock(ClientShareLinkRepository.class);
    private final PortalClientMessages port = mock(PortalClientMessages.class);
    private final PortalDecisionClientMessages listener =
            new PortalDecisionClientMessages(links, port, "https://portal.example/");

    private ClientShareLink link(String email, boolean verified, String unsubToken) {
        return ClientShareLink.builder().id("link-1").notifyEmail(email)
                .notifyEmailVerifiedAt(verified ? LocalDateTime.now() : null).notifyEmailUnsubToken(unsubToken).build();
    }

    private static PortalDecisionNotificationEvent event(PortalDecisionNotificationEvent.Decision decision, String email,
                                                         boolean closed) {
        return new PortalDecisionNotificationEvent("task-1", "ws-1", "agency-1", "editor-1", "manager-1", null, "Promo", decision,
                "link-1", 7, "Acme", email, TaskStatusCatalog.REVIEW_A5,
                closed ? TaskStatusCatalog.COMPLETED : TaskStatusCatalog.REVIEW_A6, !closed, closed, AT);
    }

    @Test
    void approve_isConfirmedAtTheVerifiedNotifyEmailWithThePortalsUnsubscribeLink() {
        when(links.findById("link-1")).thenReturn(Optional.of(link("owner@acme.example", true, "unsub-1")));

        listener.onDecision(event(PortalDecisionNotificationEvent.Decision.APPROVED, "owner@acme.example", false));

        ArgumentCaptor<PortalClientMessages.PortalDecision> sent = ArgumentCaptor.forClass(PortalClientMessages.PortalDecision.class);
        verify(port).decisionRecorded(sent.capture());
        PortalClientMessages.PortalDecision d = sent.getValue();
        assertTrue(d.approved());
        assertEquals("ws-1", d.workspaceId());
        assertEquals("task-1", d.taskId());
        assertEquals("owner@acme.example", d.notifyEmail());
        assertEquals("https://portal.example/share/notify/unsubscribe?token=unsub-1", d.unsubscribeUrl());
        assertEquals("portal-decision:task-1:link-1:APPROVED:" + AT.toEpochMilli(), d.eventKey());
    }

    /** R1 / AC17: Request changes on a Completed task — the note is kept, nothing moves, and the client still hears back. */
    @Test
    void requestChangesOnAClosedTask_isStillConfirmed() {
        when(links.findById("link-1")).thenReturn(Optional.of(link("owner@acme.example", true, "unsub-1")));

        listener.onDecision(event(PortalDecisionNotificationEvent.Decision.CHANGES_REQUESTED, "Owner@Acme.example", true));

        ArgumentCaptor<PortalClientMessages.PortalDecision> sent = ArgumentCaptor.forClass(PortalClientMessages.PortalDecision.class);
        verify(port).decisionRecorded(sent.capture());
        assertFalse(sent.getValue().approved());
    }

    @Test
    void noVerifiedAddress_unsubscribedSince_orChangedSince_getsNothing() {
        listener.onDecision(event(PortalDecisionNotificationEvent.Decision.APPROVED, null, false));
        when(links.findById("link-1")).thenReturn(Optional.of(link("owner@acme.example", false, "unsub-1")));
        listener.onDecision(event(PortalDecisionNotificationEvent.Decision.APPROVED, "owner@acme.example", false));
        when(links.findById("link-1")).thenReturn(Optional.of(link("new@acme.example", true, "unsub-1")));
        listener.onDecision(event(PortalDecisionNotificationEvent.Decision.APPROVED, "owner@acme.example", false));
        when(links.findById("link-1")).thenReturn(Optional.empty());
        listener.onDecision(event(PortalDecisionNotificationEvent.Decision.APPROVED, "owner@acme.example", false));

        verify(port, never()).decisionRecorded(any());
    }

    @Test
    void aFailureNeverEscapes() {
        when(links.findById("link-1")).thenReturn(Optional.of(link("owner@acme.example", true, "unsub-1")));
        doThrow(new IllegalStateException("boom")).when(port).decisionRecorded(any());

        assertDoesNotThrow(() -> listener.onDecision(
                event(PortalDecisionNotificationEvent.Decision.APPROVED, "owner@acme.example", false)));
    }
}
