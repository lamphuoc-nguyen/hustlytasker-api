package xyz.hustlytasker.review.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.clientchannel.api.ClientMessenger;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.api.ClientRecipientDirectory;
import xyz.hustlytasker.clientchannel.content.ClientMessageTexts;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.event.ClientDecisionEvent;
import xyz.hustlytasker.review.event.TaskSentToClientEvent;
import xyz.hustlytasker.review.portal.PortalClientMessages;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.GuestSubscriptionService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.event.TaskCompletedEvent;
import xyz.hustlytasker.task.event.TaskFixConfirmedEvent;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Status automation v2 §11, client column (W5-D) — which client message each moment sends, to whom, under which key,
 * without Docker: READY_FOR_REVIEW once per person per send (a 3-output parent sent by T1 = one message), the decision
 * confirmations (head only, R1 on a closed task, T2's one message per client for the window — AC31), AC37's "Revised,
 * pending final approval" (client round only), COMPLETED only when the task was ever exposed, the portal confirmation, a
 * failure never thrown, and no internal (Vietnamese) status name in any rendered message. The real
 * {@link ClientMessageAudience} runs over mocked sources (contacts, subscribers, links). The database paths are pinned by
 * {@code ClientMessagesIntegrationTest}.
 */
class ClientMessageListenerTest {

    private static final String WS = "ws-1";
    private static final String TASK = "task-1";
    private static final String BASE = "http://localhost:3000";
    private static final Instant NOW = Instant.parse("2026-10-04T07:35:00Z"); // 14:35 in Vietnam

    private final ClientMessenger messenger = mock(ClientMessenger.class);
    private final ClientRecipientDirectory directory = mock(ClientRecipientDirectory.class);
    private final GuestSubscriptionService subscriptions = mock(GuestSubscriptionService.class);
    private final ReviewAssetRepository assetRepository = mock(ReviewAssetRepository.class);
    private final ShareLinkRepository shareLinkRepository = mock(ShareLinkRepository.class);
    private final TaskRepository taskRepository = mock(TaskRepository.class);

    private ClientMessageListener listener;
    private Task task;

    private final ClientRecipient anna = ClientRecipient.builder().contactId("c-anna").name("Anna")
            .email("anna@client.example").phoneE164("+84901234567").slackWebhookUrl("https://hooks.slack.com/services/T1/B1/x")
            .channels(Set.of(ClientChannel.EMAIL, ClientChannel.WHATSAPP, ClientChannel.SLACK))
            .personalLink(BASE + "/r/i/anna-token").unsubscribeUrl(BASE + "/r/contact-unsubscribe?token=a").build();
    private final ClientRecipient bob = ClientRecipient.builder().contactId("c-bob").name("Bob").email("bob@client.example")
            .channels(Set.of(ClientChannel.EMAIL)).personalLink(BASE + "/r/i/bob-token")
            .unsubscribeUrl(BASE + "/r/contact-unsubscribe?token=b").build();
    /** Email on file but NOT enabled by the agency: WhatsApp only. */
    private final ClientRecipient wanda = ClientRecipient.builder().contactId("c-wanda").name("Wanda")
            .email("wanda@client.example").phoneE164("+84909999999").channels(Set.of(ClientChannel.WHATSAPP))
            .personalLink(BASE + "/r/i/wanda-token").unsubscribeUrl(BASE + "/r/contact-unsubscribe?token=w").build();

    @BeforeEach
    void wire() {
        ReviewProperties properties = new ReviewProperties();
        ClientMessageAudience audience = new ClientMessageAudience(directory, subscriptions, assetRepository,
                shareLinkRepository, properties, Clock.fixed(NOW, ZoneOffset.UTC));
        listener = new ClientMessageListener(messenger, audience, taskRepository);
        task = Task.builder().id(TASK).workspaceId(WS).title("Spring teaser").status(TaskStatusCatalog.REVIEW_A5).build();
        when(taskRepository.findById(TASK)).thenAnswer(inv -> Optional.of(task));
        when(directory.recipientsForTask(TASK)).thenReturn(List.of(anna, bob, wanda));
        when(assetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(List.of(WS), List.of(TASK)))
                .thenReturn(List.of(asset("cut-a"), asset("cut-b")));
        ShareLink clientLink = ShareLink.builder().id("share-1").slug("live-slug").workspaceId(WS).taskId(TASK)
                .name("CLIENT_BOARD").build();
        when(shareLinkRepository.findByWorkspaceIdAndTaskIdAndNameAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(WS, TASK,
                "CLIENT_BOARD")).thenReturn(List.of(clientLink));
        when(shareLinkRepository.findById("share-1")).thenReturn(Optional.of(clientLink));
    }

    // ================================================================================ READY_FOR_REVIEW (11-6)

    /**
     * 11-6 / T1 (AC28): a parent's 3 outputs sent at once is ONE message per person — the contacts on their channels, the
     * subscriber of two outputs once, the subscriber who is also a contact folded into the contact (contact wins — Wanda
     * gets no email even though her address follows a cut, the agency did not enable email for her).
     */
    @Test
    void readyForReview_threeOutputParentSentByT1_isOneMessagePerPersonForTheSend() {
        ClientRecipient follower = subscriber("follower@client.example");
        when(subscriptions.subscribersOf(eq(List.of("out-1", "out-2", "out-3")), eq(BASE + "/r/live-slug")))
                .thenReturn(List.of(follower, subscriber("BOB@client.example"), subscriber("wanda@client.example")));

        listener.onSentToClient(new TaskSentToClientEvent(WS, TASK, List.of("out-1", "out-2", "out-3"), "live-slug",
                "admin-1", List.of("v1", "v2", "v3"), TaskStatusHistory.Trigger.GUIDED_BUTTON,
                TaskStatusHistory.SwitchCode.T1, 8));

        Sent sent = sentOnce();
        assertEquals(ClientMessageKind.READY_FOR_REVIEW, sent.message().kind());
        assertEquals("ready:" + TASK + ":v8", sent.message().eventKey());
        assertEquals(TaskStatusCatalog.CLIENT_LABEL_READY_FOR_REVIEW, sent.message().clientLabel());
        assertEquals(BASE + "/r/live-slug", sent.message().link());
        assertEquals("Spring teaser", sent.message().taskTitle());
        assertEquals(List.of(anna, bob, wanda, follower), sent.recipients());
    }

    @Test
    void readyForReview_anEventWithoutTheTaskVersionStillHasOneKeyPerSend() {
        TaskSentToClientEvent old = new TaskSentToClientEvent(WS, TASK, List.of("a", "b"), "slug", "admin-1",
                List.of("va", "vb"), TaskStatusHistory.Trigger.MANUAL, null);
        assertEquals("ready:" + TASK + ":slug:va,vb", ClientMessageListener.sendKey(old));
        assertEquals("ready:" + TASK + ":slug:a,b",
                ClientMessageListener.sendKey(new TaskSentToClientEvent(WS, TASK, List.of("a", "b"), "slug", "admin-1")));
    }

    // ================================================================================ decisions (11-8, 11-9)

    /** 11-8: the client who pressed Request changes through their personal link hears back on every channel of theirs. */
    @Test
    void requestChangesOnTheReviewLink_confirmsToTheContactBehindTheSession() {
        when(directory.recipientForGuestSession("gs-anna")).thenReturn(Optional.of(anna));

        listener.onClientDecision(decision(ClientDecisionEvent.Decision.CHANGES_REQUESTED,
                ClientDecisionEvent.Source.REVIEW_LINK, List.of(client("gs-anna", "Anna", "anna@client.example")), true,
                TaskStatusCatalog.REVIEW_A6, false));

        Sent sent = sentOnce();
        assertEquals(ClientMessageKind.FEEDBACK_RECEIVED, sent.message().kind());
        assertEquals("decision:" + TASK + ":act-1", sent.message().eventKey());
        assertEquals(List.of(anna), sent.recipients());
        assertEquals(BASE + "/r/live-slug", sent.message().link(), "the link the client decided through");
    }

    /** 11-9: Approve → "your approval is recorded" (the approval completes nothing — the manager does). */
    @Test
    void approveOnTheReviewLink_isRecordedForThatClient() {
        when(directory.recipientForGuestSession("gs-bob")).thenReturn(Optional.of(bob));

        listener.onClientDecision(decision(ClientDecisionEvent.Decision.APPROVED, ClientDecisionEvent.Source.REVIEW_LINK,
                List.of(client("gs-bob", "Bob", "bob@client.example")), true, TaskStatusCatalog.REVIEW_A5, false));

        Sent sent = sentOnce();
        assertEquals(ClientMessageKind.APPROVAL_RECORDED, sent.message().kind());
        assertEquals(List.of(bob), sent.recipients());
    }

    /**
     * A typed-name guest (no personal link) is reached by EMAIL only: as a verified subscriber of the task's cuts when they
     * are one; otherwise (W5 review fix, §11 client column / AC31) by the transactional confirmation at the address their
     * decision subscribed — what {@code decisionConfirmationRecipient} answers (pending row, never unsubscribed). An
     * address it does not answer for gets nothing.
     */
    @Test
    void aTypedNameGuest_isEmailedAsASubscriberOrByTheDecisionConfirmationOnly() {
        when(directory.recipientForGuestSession(anyString())).thenReturn(Optional.empty());
        ClientRecipient verified = subscriber("guest@example.com");
        when(subscriptions.subscribersOf(eq(List.of("cut-a", "cut-b")), any())).thenReturn(List.of(verified));

        listener.onClientDecision(decision(ClientDecisionEvent.Decision.CHANGES_REQUESTED,
                ClientDecisionEvent.Source.REVIEW_LINK, List.of(client("gs-1", "Guest", " Guest@Example.com ")), true,
                TaskStatusCatalog.REVIEW_A6, false));
        assertEquals(List.of(verified), sentOnce().recipients());
        verify(subscriptions, never()).decisionConfirmationRecipient(anyString(), anyCollection(), any());

        listener.onClientDecision(decision(ClientDecisionEvent.Decision.CHANGES_REQUESTED,
                ClientDecisionEvent.Source.REVIEW_LINK, List.of(client("gs-2", "Stranger", "stranger@example.com")), true,
                TaskStatusCatalog.REVIEW_A6, false));
        verify(messenger, times(1)).send(any(), anyCollection()); // no subscription row (or unsubscribed): nothing

        ClientRecipient pending = subscriber("first@example.com");
        when(subscriptions.decisionConfirmationRecipient(eq("first@example.com"), eq(List.of("cut-a", "cut-b")), any()))
                .thenReturn(Optional.of(pending));
        listener.onClientDecision(decision(ClientDecisionEvent.Decision.APPROVED, ClientDecisionEvent.Source.REVIEW_LINK,
                List.of(client("gs-3", "First", "First@Example.com")), true, TaskStatusCatalog.REVIEW_A5, false));
        ArgumentCaptor<java.util.Collection<ClientRecipient>> to = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(messenger, times(2)).send(any(), to.capture());
        assertEquals(List.of(pending), List.copyOf(to.getValue()));
    }

    /** A typed-name guest who types a contact's address is that contact — by email only, under the contact's settings. */
    @Test
    void aTypedNameGuestWithAContactsAddress_isThatContactByEmailOnly() {
        when(directory.recipientForGuestSession(anyString())).thenReturn(Optional.empty());
        when(subscriptions.subscribersOf(anyCollection(), any())).thenReturn(List.of(subscriber("anna@client.example")));

        listener.onClientDecision(decision(ClientDecisionEvent.Decision.APPROVED, ClientDecisionEvent.Source.REVIEW_LINK,
                List.of(client("gs-1", "Anna", "ANNA@client.example")), true, TaskStatusCatalog.REVIEW_A5, false));

        ClientRecipient who = sentOnce().recipients().get(0);
        assertEquals("c-anna", who.contactId());
        assertEquals(Set.of(ClientChannel.EMAIL), who.channels());
        assertEquals(anna.personalLink(), who.personalLink());
    }

    /** R1 / AC17: Request changes on a closed (Completed) task still gets its confirmation — the status never matters. */
    @Test
    void r1_requestChangesOnAClosedTask_stillConfirmed() {
        task.setStatus(TaskStatusCatalog.COMPLETED);
        when(directory.recipientForGuestSession("gs-anna")).thenReturn(Optional.of(anna));

        listener.onClientDecision(decision(ClientDecisionEvent.Decision.CHANGES_REQUESTED,
                ClientDecisionEvent.Source.REVIEW_LINK, List.of(client("gs-anna", "Anna", "anna@client.example")), true,
                TaskStatusCatalog.COMPLETED, true));

        Sent sent = sentOnce();
        assertEquals(ClientMessageKind.FEEDBACK_RECEIVED, sent.message().kind());
        assertEquals(TaskStatusCatalog.CLIENT_LABEL_COMPLETED, sent.message().clientLabel());
    }

    /** A decision on an older cut is recorded on that cut only — the task and the team do not follow, nothing is sent. */
    @Test
    void aDecisionOnAnOlderCut_sendsNothing() {
        when(directory.recipientForGuestSession("gs-anna")).thenReturn(Optional.of(anna));

        listener.onClientDecision(decision(ClientDecisionEvent.Decision.CHANGES_REQUESTED,
                ClientDecisionEvent.Source.REVIEW_LINK, List.of(client("gs-anna", "Anna", "anna@client.example")), false,
                TaskStatusCatalog.REVIEW_A5, false));

        verify(messenger, never()).send(any(), anyCollection());
    }

    /**
     * AC31: T2 reopens the task for the window's comments — ONE message per client for the whole window: Anna commented from
     * two sessions of her personal link and once more under her typed address; a subscriber commented twice. One call, one
     * key (the window), each person once, "sent to the team on 04 Oct 2026, 14:35 (Vietnam time)".
     */
    @Test
    void ac31_t2Reopen_oneMessagePerClientForTheWholeWindow() {
        when(directory.recipientForGuestSession("gs-anna-1")).thenReturn(Optional.of(anna));
        when(directory.recipientForGuestSession("gs-anna-2")).thenReturn(Optional.of(anna));
        when(directory.recipientForGuestSession("gs-sub-1")).thenReturn(Optional.empty());
        when(directory.recipientForGuestSession("gs-sub-2")).thenReturn(Optional.empty());
        when(directory.recipientForGuestSession("gs-anna-typed")).thenReturn(Optional.empty());
        ClientRecipient sub = subscriber("sub@example.com");
        when(subscriptions.subscribersOf(anyCollection(), any())).thenReturn(List.of(sub));

        listener.onClientDecision(new ClientDecisionEvent(WS, TASK, "cut-a", "v-1", 1,
                ClientDecisionEvent.Decision.CHANGES_REQUESTED, ClientDecisionEvent.Source.CLIENT_SILENCE,
                List.of(client("gs-anna-1", "Anna", "anna@client.example"), client("gs-sub-1", "Sub", "sub@example.com"),
                        client("gs-anna-2", "Anna", "anna@client.example"), client("gs-sub-2", "Sub", "SUB@example.com"),
                        client("gs-anna-typed", "Anna", "anna@client.example")),
                "share-1", null, "comment-last", true, TaskStatusCatalog.REVIEW_A5, TaskStatusCatalog.REVIEW_A6, false, NOW));

        Sent sent = sentOnce();
        assertEquals(ClientMessageKind.FEEDBACK_SENT_TO_TEAM, sent.message().kind());
        assertEquals("t2:" + TASK + ":comment-last", sent.message().eventKey());
        assertEquals(NOW, sent.message().at());
        assertEquals(List.of(anna, sub), sent.recipients());
        ClientMessageTexts.Rendered text = ClientMessageTexts.render(sent.message(), anna, "Studio");
        assertTrue(String.join(" ", text.paragraphs()).contains("on 04 Oct 2026, 14:35 (Vietnam time)"), text.paragraphs()::toString);
    }

    // ================================================================================ portal (11-8, 11-9)

    @Test
    void portalDecision_reachesThePortalNotifyEmailOnly() {
        listener.decisionRecorded(new PortalClientMessages.PortalDecision(WS, TASK, true, "Owner@Brand.example",
                BASE + "/share/notify/unsubscribe?token=u1", "portal-decision:1"));

        Sent sent = sentOnce();
        assertEquals(ClientMessageKind.APPROVAL_RECORDED, sent.message().kind());
        assertEquals("portal-decision:1", sent.message().eventKey());
        assertNull(sent.message().link(), "the portal link cannot be rebuilt — no /r/ link offered");
        ClientRecipient who = sent.recipients().get(0);
        assertEquals(1, sent.recipients().size());
        assertEquals("owner@brand.example", who.email());
        assertEquals(Set.of(ClientChannel.EMAIL), who.channels());
        assertEquals(BASE + "/share/notify/unsubscribe?token=u1", who.unsubscribeUrl());

        listener.decisionRecorded(new PortalClientMessages.PortalDecision(WS, TASK, false, "bob@client.example",
                BASE + "/share/notify/unsubscribe?token=u2", "portal-decision:2"));
        ArgumentCaptor<ClientMessage> message = ArgumentCaptor.forClass(ClientMessage.class);
        ArgumentCaptor<Collection<ClientRecipient>> to = recipientsCaptor();
        verify(messenger, times(2)).send(message.capture(), to.capture());
        assertEquals(ClientMessageKind.FEEDBACK_RECEIVED, message.getValue().kind());
        assertEquals(List.of(bob), List.copyOf(to.getValue()), "the address is an invited contact's: the contact wins");
    }

    // ================================================================================ REVISED (11-10, AC37)

    @Test
    void ac37_clientRoundFixConfirmed_tellsEveryRecipientRevisedPendingFinalApproval() {
        when(subscriptions.subscribersOf(eq(List.of("cut-a", "cut-b")), any())).thenReturn(List.of(subscriber("s@x.example")));

        listener.onFixConfirmed(new TaskFixConfirmedEvent(WS, TASK, TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7,
                "editor-1", "cut-a", TaskStatusHistory.Trigger.VIDEO_READY, TaskStatusHistory.SwitchCode.T3, NOW));

        Sent sent = sentOnce();
        assertEquals(ClientMessageKind.REVISED_PENDING_APPROVAL, sent.message().kind());
        assertEquals("revised:" + TASK + ":" + NOW.toEpochMilli(), sent.message().eventKey());
        assertEquals(TaskStatusCatalog.CLIENT_LABEL_IN_REVIEW, sent.message().clientLabel());
        assertEquals(4, sent.recipients().size());
    }

    @Test
    void anInternalFixConfirmed_tellsTheClientNothing() {
        listener.onFixConfirmed(new TaskFixConfirmedEvent(WS, TASK, TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A4,
                "editor-1", "cut-a", TaskStatusHistory.Trigger.GUIDED_BUTTON, null, NOW));

        verify(messenger, never()).send(any(), anyCollection());
        verify(directory, never()).recipientsForTask(anyString());
    }

    // ================================================================================ COMPLETED (11-11)

    @Test
    void completed_onlyWhenTheTaskWasEverExposedToTheClient() {
        when(subscriptions.subscribersOf(anyCollection(), any())).thenReturn(List.of());

        listener.onCompleted(new TaskCompletedEvent(WS, TASK, TaskStatusCatalog.REVIEW_A4, "editor-1", "admin-1", false,
                TaskStatusHistory.Trigger.MANUAL, NOW));
        verify(messenger, never()).send(any(), anyCollection());

        listener.onCompleted(new TaskCompletedEvent(WS, TASK, TaskStatusCatalog.REVIEW_A5, "editor-1", "admin-1", true,
                TaskStatusHistory.Trigger.MANUAL, NOW));
        Sent sent = sentOnce();
        assertEquals(ClientMessageKind.COMPLETED, sent.message().kind());
        assertEquals("completed:" + TASK + ":" + NOW.toEpochMilli(), sent.message().eventKey());
        assertEquals(TaskStatusCatalog.CLIENT_LABEL_COMPLETED, sent.message().clientLabel());
        assertEquals(List.of(anna, bob, wanda), sent.recipients());
    }

    // ================================================================================ §15, §4/§12

    /** §15: nothing a client message does can throw into the action — not the directory, not the messenger. */
    @Test
    void aFailureNeverEscapes() {
        when(directory.recipientsForTask(TASK)).thenThrow(new IllegalStateException("db down"));
        when(directory.recipientForGuestSession(anyString())).thenThrow(new IllegalStateException("db down"));
        doThrow(new IllegalStateException("bug")).when(messenger).send(any(), anyCollection());

        assertDoesNotThrow(() -> listener.onSentToClient(new TaskSentToClientEvent(WS, TASK, List.of("a"), "s", "x")));
        assertDoesNotThrow(() -> listener.onClientDecision(decision(ClientDecisionEvent.Decision.APPROVED,
                ClientDecisionEvent.Source.REVIEW_LINK, List.of(client("gs", "A", "a@b.example")), true,
                TaskStatusCatalog.REVIEW_A5, false)));
        assertDoesNotThrow(() -> listener.onFixConfirmed(new TaskFixConfirmedEvent(WS, TASK, TaskStatusCatalog.REVIEW_A6,
                TaskStatusCatalog.REVIEW_A7, "e", null, TaskStatusHistory.Trigger.MANUAL, null, NOW)));
        assertDoesNotThrow(() -> listener.onCompleted(new TaskCompletedEvent(WS, TASK, TaskStatusCatalog.REVIEW_A5, "e",
                "a", true, TaskStatusHistory.Trigger.MANUAL, NOW)));
        assertDoesNotThrow(() -> listener.decisionRecorded(new PortalClientMessages.PortalDecision(WS, TASK, true,
                "a@b.example", "u", "k")));
        assertDoesNotThrow(() -> listener.decisionRecorded(null));
    }

    /** A task gone (or in another workspace than the event says) is nobody's message. */
    @Test
    void anUnknownTaskSendsNothing() {
        listener.onCompleted(new TaskCompletedEvent("other-ws", TASK, TaskStatusCatalog.REVIEW_A5, "e", "a", true,
                TaskStatusHistory.Trigger.MANUAL, NOW));
        listener.onSentToClient(new TaskSentToClientEvent(WS, "missing", List.of("a"), "s", "x"));
        verify(messenger, never()).send(any(), anyCollection());
    }

    /**
     * §4/§12, 11-17: whatever status the task is in, no client message ever prints an internal status name — every kind
     * rendered for a contact and for a subscriber, with the task in each of the statuses it can be in.
     */
    @Test
    void noInternalStatusNameInAnyClientMessage() {
        when(directory.recipientForGuestSession(anyString())).thenReturn(Optional.of(anna));
        when(subscriptions.subscribersOf(anyCollection(), any())).thenReturn(List.of(subscriber("s@x.example")));
        List<String> internal = TaskStatusCatalog.VALID.stream().filter(s -> !s.chars().allMatch(c -> c < 128)).toList();
        assertFalse(internal.isEmpty());

        for (String status : TaskStatusCatalog.VALID) {
            task.setStatus(status);
            task.setTitle("Teaser");
            listener.onSentToClient(new TaskSentToClientEvent(WS, TASK, List.of("cut-a"), "live-slug", "a", null, null,
                    null, 1));
            listener.onClientDecision(decision(ClientDecisionEvent.Decision.CHANGES_REQUESTED,
                    ClientDecisionEvent.Source.REVIEW_LINK, List.of(client("gs", "A", "a@b.example")), true, status, false));
            listener.onClientDecision(new ClientDecisionEvent(WS, TASK, "cut-a", "v", 1,
                    ClientDecisionEvent.Decision.CHANGES_REQUESTED, ClientDecisionEvent.Source.CLIENT_SILENCE,
                    List.of(client("gs", "A", "a@b.example")), "share-1", null, "c", true, status, status, false, NOW));
            listener.onClientDecision(decision(ClientDecisionEvent.Decision.APPROVED,
                    ClientDecisionEvent.Source.REVIEW_LINK, List.of(client("gs", "A", "a@b.example")), true, status, false));
            listener.onFixConfirmed(new TaskFixConfirmedEvent(WS, TASK, TaskStatusCatalog.REVIEW_A6, status, "e", null,
                    TaskStatusHistory.Trigger.MANUAL, null, NOW));
            listener.onFixConfirmed(new TaskFixConfirmedEvent(WS, TASK, TaskStatusCatalog.REVIEW_A6,
                    TaskStatusCatalog.REVIEW_A7, "e", null, TaskStatusHistory.Trigger.MANUAL, null, NOW));
            listener.onCompleted(new TaskCompletedEvent(WS, TASK, status, "e", "a", true, TaskStatusHistory.Trigger.MANUAL,
                    NOW));
            listener.decisionRecorded(new PortalClientMessages.PortalDecision(WS, TASK, false, "p@x.example", "u", "k"));
        }

        ArgumentCaptor<ClientMessage> messages = ArgumentCaptor.forClass(ClientMessage.class);
        ArgumentCaptor<Collection<ClientRecipient>> recipients = recipientsCaptor();
        verify(messenger, org.mockito.Mockito.atLeastOnce()).send(messages.capture(), recipients.capture());
        Set<ClientMessageKind> seen = java.util.EnumSet.noneOf(ClientMessageKind.class);
        for (int i = 0; i < messages.getAllValues().size(); i++) {
            ClientMessage message = messages.getAllValues().get(i);
            seen.add(message.kind());
            for (ClientRecipient recipient : recipients.getAllValues().get(i)) {
                ClientMessageTexts.Rendered text = ClientMessageTexts.render(message, recipient, "Studio");
                String all = String.join("\n", text.subject(), String.join("\n", text.paragraphs()),
                        String.valueOf(text.footnote()), text.slackText(), String.join("\n", text.whatsappParams()));
                for (String name : internal) {
                    assertFalse(all.contains(name), () -> message.kind() + " printed '" + name + "': " + all);
                }
            }
        }
        assertEquals(java.util.EnumSet.complementOf(java.util.EnumSet.of(ClientMessageKind.INVITE)), seen,
                "every W5-D kind was rendered");
    }

    // ================================================================================ helpers

    private record Sent(ClientMessage message, List<ClientRecipient> recipients) {
    }

    private Sent sentOnce() {
        ArgumentCaptor<ClientMessage> message = ArgumentCaptor.forClass(ClientMessage.class);
        ArgumentCaptor<Collection<ClientRecipient>> recipients = recipientsCaptor();
        verify(messenger, times(1)).send(message.capture(), recipients.capture());
        return new Sent(message.getValue(), new ArrayList<>(recipients.getValue()));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<Collection<ClientRecipient>> recipientsCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(Collection.class);
    }

    private static ClientRecipient subscriber(String email) {
        return ClientRecipient.emailOnly(null, email.toLowerCase(), BASE + "/r/live-slug",
                BASE + "/r/unsubscribe?token=" + email.hashCode());
    }

    private static ClientDecisionEvent.Client client(String sessionId, String name, String email) {
        return new ClientDecisionEvent.Client(sessionId, name, email);
    }

    private static ClientDecisionEvent decision(ClientDecisionEvent.Decision decision, ClientDecisionEvent.Source source,
                                                List<ClientDecisionEvent.Client> clients, boolean head, String after,
                                                boolean closed) {
        return new ClientDecisionEvent(WS, TASK, "cut-a", "v-1", 1, decision, source, clients, "share-1", null, "act-1",
                head, TaskStatusCatalog.REVIEW_A5, after, closed, NOW);
    }

    private static ReviewAsset asset(String id) {
        return ReviewAsset.builder().id(id).workspaceId(WS).taskId(TASK).build();
    }
}
