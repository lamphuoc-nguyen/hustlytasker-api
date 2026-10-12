package xyz.hustlytasker.review.service.impl;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.api.ClientRecipientDirectory;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.event.ClientDecisionEvent;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.GuestSubscriptionService;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * W5-D — {@link ClientMessageAudience}'s rules on their own: contact vs subscriber de-dup by normalised email (the contact
 * wins, even one the agency may not email), the actor rules, the portal address, and which {@code /r/} link a message
 * without a personal link opens (never a revoked or expired one).
 */
class ClientMessageAudienceTest {

    private static final String WS = "ws-1";
    private static final String TASK = "task-1";
    private static final Instant NOW = Instant.parse("2026-10-04T07:00:00Z");

    private final ClientRecipientDirectory directory = mock(ClientRecipientDirectory.class);
    private final GuestSubscriptionService subscriptions = mock(GuestSubscriptionService.class);
    private final ShareLinkRepository shareLinkRepository = mock(ShareLinkRepository.class);
    private final ClientMessageAudience audience = new ClientMessageAudience(directory, subscriptions,
            mock(ReviewAssetRepository.class), shareLinkRepository, new ReviewProperties(), Clock.fixed(NOW, ZoneOffset.UTC));

    private final ClientRecipient emailOff = ClientRecipient.builder().contactId("c-1").name("Off").email("off@client.example")
            .phoneE164("+84900000001").channels(Set.of(ClientChannel.WHATSAPP)).personalLink("p1").unsubscribeUrl("u1").build();

    @Test
    void everyone_contactWinsOverASubscriberWithTheSameAddress_evenWhenItMayNotBeEmailed() {
        when(directory.recipientsForTask(TASK)).thenReturn(List.of(emailOff));
        ClientRecipient same = ClientRecipient.emailOnly(null, "OFF@client.example", "l", "u");
        ClientRecipient other = ClientRecipient.emailOnly(null, "other@x.example", "l", "u");
        when(subscriptions.subscribersOf(anyCollection(), any())).thenReturn(List.of(same, other));

        assertEquals(List.of(emailOff, other), audience.everyone(TASK, List.of("cut"), "l"));
    }

    @Test
    void actors_aTypedAddressOfAContactWhoMayNotBeEmailed_getsNothing() {
        when(directory.recipientsForTask(TASK)).thenReturn(List.of(emailOff));
        when(directory.recipientForGuestSession("gs")).thenReturn(Optional.empty());
        when(subscriptions.subscribersOf(anyCollection(), any()))
                .thenReturn(List.of(ClientRecipient.emailOnly(null, "off@client.example", "l", "u")));

        assertTrue(audience.actors(TASK, List.of(new ClientDecisionEvent.Client("gs", "Off", "off@client.example")),
                List.of("cut"), "l").isEmpty());
        assertTrue(audience.actors(TASK, List.of(new ClientDecisionEvent.Client(null, "X", "not-an-email")),
                List.of("cut"), "l").isEmpty());
        assertTrue(audience.actors(TASK, null, List.of("cut"), "l").isEmpty());
    }

    @Test
    void portalClient_isTheVerifiedAddressEmailOnly() {
        when(directory.recipientsForTask(TASK)).thenReturn(List.of());

        List<ClientRecipient> to = audience.portalClient(TASK, " Owner@Brand.example ", "unsub");
        assertEquals(1, to.size());
        assertEquals("owner@brand.example", to.get(0).email());
        assertEquals(Set.of(ClientChannel.EMAIL), to.get(0).channels());
        assertEquals("unsub", to.get(0).unsubscribeUrl());
        assertTrue(audience.portalClient(TASK, null, "unsub").isEmpty());
    }

    @Test
    void reviewLink_theDecisionsLinkWhileLive_elseTheTasksLiveClientLink_neverADeadOne() {
        LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
        ShareLink decided = ShareLink.builder().id("decided").slug("decided-slug").workspaceId(WS).build();
        ShareLink revoked = ShareLink.builder().id("revoked").slug("revoked-slug").workspaceId(WS)
                .revokedAt(now.minusMinutes(1)).build();
        ShareLink elsewhere = ShareLink.builder().id("elsewhere").slug("x").workspaceId("other-ws").build();
        ShareLink expiredBoard = ShareLink.builder().id("old").slug("old-slug").workspaceId(WS).taskId(TASK)
                .name("CLIENT_BOARD").expiresAt(now.minusDays(1)).build();
        ShareLink board = ShareLink.builder().id("board").slug("board-slug").workspaceId(WS).taskId(TASK)
                .name("CLIENT_BOARD").build();
        when(shareLinkRepository.findById("decided")).thenReturn(Optional.of(decided));
        when(shareLinkRepository.findById("revoked")).thenReturn(Optional.of(revoked));
        when(shareLinkRepository.findById("elsewhere")).thenReturn(Optional.of(elsewhere));
        when(shareLinkRepository.findByWorkspaceIdAndTaskIdAndNameAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(WS, TASK,
                "CLIENT_BOARD")).thenReturn(List.of(expiredBoard, board));

        assertEquals("http://localhost:3000/r/decided-slug", audience.reviewLinkOf(WS, TASK, "decided"));
        assertEquals("http://localhost:3000/r/board-slug", audience.reviewLinkOf(WS, TASK, "revoked"));
        assertEquals("http://localhost:3000/r/board-slug", audience.reviewLinkOf(WS, TASK, "elsewhere"));
        assertEquals("http://localhost:3000/r/board-slug", audience.reviewLinkOf(WS, TASK, null));

        when(shareLinkRepository.findByWorkspaceIdAndTaskIdAndNameAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(WS, TASK,
                "CLIENT_BOARD")).thenReturn(List.of(expiredBoard));
        assertNull(audience.reviewLinkOf(WS, TASK, null), "a dead door is no link");
        assertNull(audience.reviewLink(" "));
    }
}
