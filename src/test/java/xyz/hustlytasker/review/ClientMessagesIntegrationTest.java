package xyz.hustlytasker.review;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.Invocation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.service.EmailDeliveryException;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.BrandKind;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.review.service.GuestSubscriptionService;
import xyz.hustlytasker.clientchannel.entity.ClientDeliveryStatus;
import xyz.hustlytasker.clientchannel.entity.ClientMessageDelivery;
import xyz.hustlytasker.clientchannel.repository.ClientMessageDeliveryRepository;
import xyz.hustlytasker.crm.entity.ClientContact;
import xyz.hustlytasker.crm.repository.ClientContactRepository;
import xyz.hustlytasker.crm.repository.ClientInviteRepository;
import xyz.hustlytasker.crm.service.impl.ClientContactLinks;
import xyz.hustlytasker.integration.service.TokenEncryptionService;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.review.entity.GuestSubscription;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.GuestSubscriptionRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.scheduler.ClientFeedbackReopenJob;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.AutomationSwitchesFixture;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Status automation v2 §11, client column (W5-D) on real Postgres, through the real endpoints and the client channel layer
 * (email through the mock-mode EmailService, WhatsApp and Slack MOCKED — nothing leaves the test; every delivery is read
 * back from the delivery log):
 * <ul>
 *   <li>AC28 / 11-6: T1 sends a 3-output parent — ONE READY_FOR_REVIEW per person for the send; a subscriber who is a
 *       contact is the contact (contact wins, also when the agency did not enable the contact's email); the contact's
 *       channel toggles decide; unsubscribed and pending subscribers get nothing;</li>
 *   <li>a failing channel (email throwing) never fails Approve &amp; send, and the other channels still go (§15);</li>
 *   <li>AC31: T2 reopens the task — ONE message per client for the whole window, however many comments and sessions;</li>
 *   <li>AC37: the client-round fix confirmed — "Revised, pending final approval" to every recipient; the internal round
 *       tells the client nothing;</li>
 *   <li>11-11: COMPLETED only when the task was ever shown to the client;</li>
 *   <li>11-8 / 11-9 on {@code /r/}: the client who pressed hears back — the contact behind a personal link on their channels,
 *       a typed-name guest by email at the address their decision subscribed (never an unsubscribed one); R1: also on a
 *       closed task;</li>
 *   <li>11-8 / 11-9 in the portal: the portal link's verified notify email, with the portal's unsubscribe link;</li>
 *   <li>§4/§12: no client email ever prints an internal (Vietnamese) status name.</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ClientMessagesIntegrationTest {

    @Container
    public static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    public static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    private static final String WEBHOOK = "https://hooks.slack.com/services/T0001/B0002/abcdWXYZ";
    private static final String SHARE = "/api/v1/review/share/";
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 12, 31, 18, 0);

    @MockitoBean private JavaMailSender javaMailSender;
    /** The real (mock-mode) EmailService, watched: what each client email says, and a failing channel on demand. */
    @MockitoSpyBean private EmailService emailService;
    /** T2's minute job is replaced so its cron cannot fire between steps; {@link #runReopen} sweeps in its place. */
    @MockitoBean private ClientFeedbackReopenJob reopenJob;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private TokenEncryptionService encryption;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceSettingsRepository settingsRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskStatusHistoryRepository historyRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private GuestSubscriptionRepository guestSubscriptionRepository;
    @Autowired private ClientContactRepository contactRepository;
    @Autowired private ClientInviteRepository inviteRepository;
    @Autowired private ClientMessageDeliveryRepository deliveryRepository;
    @Autowired private ClientShareLinkRepository clientShareLinkRepository;
    @Autowired private ClientFeedbackReopenService reopenService;
    @Autowired private GuestSubscriptionService guestSubscriptionService;

    // ================================================================================ AC28 / 11-6

    /**
     * AC28 / 11-6: T1 on, the last of a parent's 3 outputs approved — the whole parent goes, and every person hears ONCE
     * for the send: Anna (every channel), Bob (email; also subscribed to a cut — he is the contact), Wanda (WhatsApp only:
     * her address follows a cut, but the agency did not enable email for her — the contact wins, no email), a guest who
     * follows two outputs (one email). An unsubscribed and a pending subscriber get nothing.
     */
    @Test
    void ac28_t1SendsAThreeOutputParent_oneReadyForReviewPerPersonForTheSend() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A2, TaskKind.PARENT, st -> st.setAdvanceParentOnOutputsApproved(true));
        ReviewAsset wide = cut(s);
        ReviewAsset square = cut(s);
        ReviewAsset vertical = cut(s);
        assetRepository.setStatus(wide.getId(), TaskStatusCatalog.COMPLETED);
        assetRepository.setStatus(square.getId(), TaskStatusCatalog.COMPLETED);
        String follower = "follower-" + UUID.randomUUID() + "@example.com";
        String gone = "gone-" + UUID.randomUUID() + "@example.com";
        String pending = "pending-" + UUID.randomUUID() + "@example.com";
        follow(s, follower, wide, true, false);
        follow(s, follower, vertical, true, false);
        follow(s, s.bob().getEmail().toUpperCase(), square, true, false);
        follow(s, s.wanda().getEmail(), wide, true, false);
        follow(s, gone, wide, true, true);
        follow(s, pending, square, false, false);

        decide(s.admin(), vertical, TaskStatusCatalog.COMPLETED).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentAdvance").value("SENT"));
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(s.task()).getStatus());
        String slug = liveClientLink(s.task()).getSlug();

        List<ClientMessageDelivery> rows = settled(s.task(), ClientMessageKind.READY_FOR_REVIEW, 6);
        assertEquals(Set.of(
                        "EMAIL|" + s.anna().getEmail(), "WHATSAPP|+84901234567", "SLACK|" + s.anna().getId(),
                        "EMAIL|" + s.bob().getEmail(),
                        "WHATSAPP|+84907654321",
                        "EMAIL|" + follower),
                keys(rows));
        assertEquals(1, rows.stream().map(ClientMessageDelivery::getEventKey).distinct().count(), "one event: the send");
        assertTrue(rows.stream().allMatch(d -> d.getStatus() == ClientDeliveryStatus.MOCKED), rows::toString);
        assertEquals(s.bob().getId(), rows.stream().filter(d -> d.getRecipientKey().equals(s.bob().getEmail()))
                .findFirst().orElseThrow().getContactId(), "contact wins over the same address as a subscriber");

        String subject = "\"" + s.task().getTitle() + "\" is ready for your review";
        verify(emailService).sendClientMessageEmail(eq(s.bob().getEmail()), eq(subject), anyList(), any(),
                argThat(url -> url != null && url.contains("/r/i/")), any(), argThat(u -> u != null && u.contains("/r/contact-unsubscribe?token=")),
                any());
        verify(emailService).sendClientMessageEmail(eq(follower), eq(subject), anyList(), any(),
                argThat(url -> url != null && url.endsWith("/r/" + slug)), any(), argThat(u -> u != null && u.contains("/r/unsubscribe?token=")),
                any());
        for (String nobody : List.of(gone, pending, s.wanda().getEmail())) {
            verify(emailService, never()).sendClientMessageEmail(eq(nobody), anyString(), anyList(), any(), any(), any(),
                    anyString(), any());
        }
        assertNoInternalStatusInClientEmails();
    }

    /** §15: the email channel throws — Approve &amp; send still succeeds, the failure is on record, the rest still go. */
    @Test
    void aFailingChannelNeverFailsTheSend_andTheOtherChannelsStillGo() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, st -> { });
        ReviewAsset cut = cut(s);
        String follower = "follower-" + UUID.randomUUID() + "@example.com";
        follow(s, follower, cut, true, false);
        doThrow(new EmailDeliveryException("Gửi email CLIENT_MESSAGE thất bại: 503", null))
                .when(emailService).sendClientMessageEmail(anyString(), anyString(), anyList(), any(), any(), any(),
                        anyString(), any());

        mockMvc.perform(post("/api/v1/review/assets/" + cut.getId() + "/approve-send").with(csrf())
                        .header("Authorization", bearer(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.REVIEW_A5));
        assertEquals(TaskStatusCatalog.REVIEW_A5, reload(s.task()).getStatus());

        List<ClientMessageDelivery> rows = settled(s.task(), ClientMessageKind.READY_FOR_REVIEW, 6);
        Map<ClientChannel, Set<ClientDeliveryStatus>> byChannel = rows.stream().collect(Collectors.groupingBy(
                ClientMessageDelivery::getChannel, Collectors.mapping(ClientMessageDelivery::getStatus, Collectors.toSet())));
        assertEquals(Set.of(ClientDeliveryStatus.FAILED), byChannel.get(ClientChannel.EMAIL));
        assertEquals(Set.of(ClientDeliveryStatus.MOCKED), byChannel.get(ClientChannel.WHATSAPP));
        assertEquals(Set.of(ClientDeliveryStatus.MOCKED), byChannel.get(ClientChannel.SLACK));
        assertEquals(3, rows.stream().filter(d -> d.getChannel() == ClientChannel.EMAIL).count());
    }

    // ================================================================================ AC31 (T2)

    /**
     * AC31: T2 on, the client comments and presses nothing — when the window closes the task is A6 and each client gets ONE
     * message for the whole window: Anna commented from two sessions of her personal link (all her channels, once), a
     * verified subscriber commented twice under their typed address (one email), with the time in Vietnam time. Later
     * sweeps send nothing again.
     */
    @Test
    void ac31_t2Reopen_oneMessagePerClientForTheWholeWindow() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5, TaskKind.MEDIA, st -> {
            st.setReopenAfterClientFeedback(true);
            st.setMoveOnClientChanges(true);
        });
        jdbcTemplate.update("UPDATE \"WorkspaceSettings\" SET \"reopenAfterClientFeedbackSince\" = ? WHERE \"workspaceId\" = ?",
                minutesAgo(180), s.ws().getId());
        sentEarlier(s, minutesAgo(120));
        ReviewAsset cut = cut(s);
        ShareLink link = clientLink(s, cut);
        String head = cut.getCurrentVersionId();
        String subscriber = "sub-" + UUID.randomUUID() + "@example.com";
        follow(s, subscriber, cut, true, false);

        String annaToken = tokenOf(s, s.anna());
        List<String> comments = new ArrayList<>();
        comments.add(comment(link, head, "logo too small", guestTokenOf(annaToken), null));
        comments.add(comment(link, head, "music is loud", guestTokenOf(annaToken), null));
        comments.add(comment(link, head, "font please", null, subscriber));
        comments.add(comment(link, head, "and the outro", null, subscriber.toUpperCase()));
        for (int i = 0; i < comments.size(); i++) {
            jdbcTemplate.update("UPDATE \"ReviewComment\" SET \"createdAt\" = ? WHERE id = ?", minutesAgo(45 - i * 3),
                    comments.get(i));
        }

        runReopen();
        assertEquals(TaskStatusCatalog.REVIEW_A6, reload(s.task()).getStatus());
        List<ClientMessageDelivery> rows = settled(s.task(), ClientMessageKind.FEEDBACK_SENT_TO_TEAM, 4);
        assertEquals(Set.of("EMAIL|" + s.anna().getEmail(), "WHATSAPP|+84901234567", "SLACK|" + s.anna().getId(),
                "EMAIL|" + subscriber), keys(rows));
        assertEquals(1, rows.stream().map(ClientMessageDelivery::getEventKey).distinct().count());

        runReopen();
        runReopen();
        assertEquals(4, settled(s.task(), ClientMessageKind.FEEDBACK_SENT_TO_TEAM, 4).size(), "R8: never again");
        verify(emailService).sendClientMessageEmail(eq(subscriber), anyString(),
                argThat(paragraphs -> paragraphs != null && paragraphs.stream().anyMatch(p -> p.contains("(Vietnam time)"))), any(), any(),
                any(), anyString(), any());
        assertNoInternalStatusInClientEmails();
    }

    // ================================================================================ AC37 (11-10)

    /**
     * AC37: Confirm fix done in the client round (A6 → A7) — every recipient: "Revised, pending final approval", as a status
     * update without a review link (W5 review fix).
     */
    @Test
    void ac37_clientRoundFixConfirmed_tellsEveryRecipientRevisedPendingFinalApproval() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A6, TaskKind.MEDIA, st -> { });
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = 'CHANGES' WHERE id = ?", s.task().getId());
        ReviewAsset cut = cut(s);
        String subscriber = "sub-" + UUID.randomUUID() + "@example.com";
        follow(s, subscriber, cut, true, false);

        confirmFix(s.editor(), cut).andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A7, reload(s.task()).getStatus());

        List<ClientMessageDelivery> rows = settled(s.task(), ClientMessageKind.REVISED_PENDING_APPROVAL, 6);
        assertEquals(Set.of("EMAIL|" + s.anna().getEmail(), "WHATSAPP|+84901234567", "SLACK|" + s.anna().getId(),
                "EMAIL|" + s.bob().getEmail(), "WHATSAPP|+84907654321", "EMAIL|" + subscriber), keys(rows));
        // W5 review fix: a status update with no review button or link — nothing new is in front of the client yet (R5).
        verify(emailService).sendClientMessageEmail(eq(subscriber),
                eq("\"" + s.task().getTitle() + "\": revised, pending final approval"),
                argThat(paragraphs -> paragraphs != null && paragraphs.stream()
                        .anyMatch(p -> p.contains("Our team is giving it a final check"))),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(), any(), anyString(), any());

        // The team's own round (A3 → A4) is never the client's business.
        Scene internal = scene(TaskStatusCatalog.REVIEW_A3, TaskKind.MEDIA, st -> { });
        ReviewAsset internalCut = cut(internal);
        confirmFix(internal.editor(), internalCut).andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.REVIEW_A4, reload(internal.task()).getStatus());
        assertTrue(settled(internal.task(), ClientMessageKind.REVISED_PENDING_APPROVAL, 0).isEmpty());
        assertNoInternalStatusInClientEmails();
    }

    // ================================================================================ 11-11

    /** 11-11: Completed reaches the client ONLY when the task was ever shown to them. */
    @Test
    void completed_onlyWhenTheTaskWasEverShownToTheClient() throws Exception {
        Scene never = scene(TaskStatusCatalog.REVIEW_A4, TaskKind.MEDIA, st -> { });
        cut(never);
        Scene shown = scene(TaskStatusCatalog.REVIEW_A5, TaskKind.MEDIA, st -> { });
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = 'AWAITING' WHERE id = ?", shown.task().getId());
        clientLink(shown, cut(shown));

        move(never.admin(), never.task(), TaskStatusCatalog.COMPLETED).andExpect(status().isOk());
        move(shown.admin(), shown.task(), TaskStatusCatalog.COMPLETED).andExpect(status().isOk());

        List<ClientMessageDelivery> rows = settled(shown.task(), ClientMessageKind.COMPLETED, 5);
        assertEquals(Set.of("EMAIL|" + shown.anna().getEmail(), "WHATSAPP|+84901234567", "SLACK|" + shown.anna().getId(),
                "EMAIL|" + shown.bob().getEmail(), "WHATSAPP|+84907654321"), keys(rows));
        assertTrue(settled(never.task(), ClientMessageKind.COMPLETED, 0).isEmpty(), "never shown: nothing to tell");
        verify(emailService).sendClientMessageEmail(eq(shown.bob().getEmail()),
                eq("\"" + shown.task().getTitle() + "\" is complete"),
                argThat(paragraphs -> paragraphs != null && paragraphs.contains("Status: Completed")), any(), any(), any(), anyString(), any());
        assertNoInternalStatusInClientEmails();
    }

    // ================================================================================ 11-8 / 11-9 on /r/

    /**
     * 11-8 / 11-9 on {@code /r/}: Anna presses Request changes through her personal link — confirmed on all her channels; a
     * verified subscriber who requests changes under their typed address gets one email. W5 review fix (§11 client column,
     * AC31 — this test asserted "nothing" before): a typed-name guest without a verified subscription who approves gets
     * the ONE transactional confirmation of that approval, at the address their decision just sent the PIN to, with the
     * pending subscription's unsubscribe link; an address that unsubscribed gets nothing at all.
     */
    @Test
    void reviewLinkDecisions_confirmTheClientWhoPressed_neverAnUnsubscribedAddress() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5, TaskKind.MEDIA, st -> st.setMoveOnClientChanges(true));
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = 'AWAITING' WHERE id = ?", s.task().getId());
        ReviewAsset cut = cut(s);
        ShareLink link = clientLink(s, cut);
        String head = cut.getCurrentVersionId();
        String subscriber = "sub-" + UUID.randomUUID() + "@example.com";
        follow(s, subscriber, cut, true, false);
        String stranger = "stranger-" + UUID.randomUUID() + "@example.com";
        String gone = "gone-" + UUID.randomUUID() + "@example.com";
        follow(s, gone, cut, false, true);

        decision(link, head, "REQUEST_CHANGES", guestTokenOf(tokenOf(s, s.anna())), null).andExpect(status().isOk());
        assertEquals(Set.of("EMAIL|" + s.anna().getEmail(), "WHATSAPP|+84901234567", "SLACK|" + s.anna().getId()),
                keys(settled(s.task(), ClientMessageKind.FEEDBACK_RECEIVED, 3)));
        // W7: a contact on their personal link is never sent the typed-name PIN email (nor subscribed by it).
        verify(emailService, never()).sendGuestSubscriptionPin(eq(s.anna().getEmail()), anyString(), anyString(), any());
        assertTrue(guestSubscriptionRepository.findByEmailAndAssetId(s.anna().getEmail(), cut.getId()).isEmpty());

        decision(link, head, "APPROVE", null, stranger).andExpect(status().isOk());
        assertEquals(Set.of("EMAIL|" + stranger), keys(settled(s.task(), ClientMessageKind.APPROVAL_RECORDED, 1)),
                "the typed address their approval subscribed (pending): its confirmation, once");
        GuestSubscription pending = guestSubscriptionRepository.findByEmailAndAssetId(stranger, cut.getId()).orElseThrow();
        assertNull(pending.getVerifiedAt(), "still no consent to updates: only the PIN verifies");
        verify(emailService).sendClientMessageEmail(eq(stranger), eq("Your approval of \"" + s.task().getTitle()
                        + "\" is recorded"), anyList(), any(), any(), any(),
                argThat((String url) -> url != null && url.endsWith("/r/unsubscribe?token=" + pending.getUnsubscribeToken())),
                any());

        decision(link, head, "REQUEST_CHANGES", null, subscriber).andExpect(status().isOk());
        List<ClientMessageDelivery> received = settled(s.task(), ClientMessageKind.FEEDBACK_RECEIVED, 4);
        assertEquals(4, received.size(), received::toString);
        assertTrue(keys(received).contains("EMAIL|" + subscriber));

        // An address that unsubscribed approves (a real flip: the cut was at "changes requested"): no mail of any kind.
        decision(link, head, "APPROVE", null, gone).andExpect(status().isOk());
        assertEquals(Set.of("EMAIL|" + stranger), keys(settled(s.task(), ClientMessageKind.APPROVAL_RECORDED, 2)));
        verify(emailService, never()).sendClientMessageEmail(eq(gone), anyString(), anyList(), any(), any(), any(),
                any(), any());
        assertNoInternalStatusInClientEmails();
    }

    /**
     * W7 review fix — the {@code /r/} typed-name email machinery never reaches a client the agency addresses on its own
     * terms:
     * <ul>
     *   <li>a contact deciding through their personal link gets no "Your verification code" email and no pending
     *       subscription — also Wanda, whose email the agency switched off (the page never shows them the PIN entry);</li>
     *   <li>an address that opted out of the agency's client emails (contact unsubscribe link, V74), no longer a live
     *       contact, gets no PIN when it decides under its typed name or asks for a code, no confirmation, and is dropped
     *       from the update recipients although it still holds a verified subscription.</li>
     * </ul>
     */
    @Test
    void reviewLinkEmails_neverAPinToAContactsPersonalLink_norAnyEmailToAnOptedOutAddress() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5, TaskKind.MEDIA, st -> st.setMoveOnClientChanges(true));
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = 'AWAITING' WHERE id = ?", s.task().getId());
        ReviewAsset cut = cut(s);
        ShareLink link = clientLink(s, cut);
        String head = cut.getCurrentVersionId();

        decision(link, head, "REQUEST_CHANGES", guestTokenOf(tokenOf(s, s.wanda())), null).andExpect(status().isOk());
        assertEquals(Set.of("WHATSAPP|+84907654321"), keys(settled(s.task(), ClientMessageKind.FEEDBACK_RECEIVED, 1)),
                "Wanda hears back on the channel the agency enabled for her, and on nothing else");
        verify(emailService, never()).sendGuestSubscriptionPin(eq(s.wanda().getEmail()), anyString(), anyString(), any());
        assertTrue(guestSubscriptionRepository.findByEmailAndAssetId(s.wanda().getEmail(), cut.getId()).isEmpty(),
                "no pending subscription for a personal-link session");

        // An address that clicked the contact unsubscribe link once, and is no longer a live contact of this task.
        String optedOut = "optedout-" + UUID.randomUUID() + "@example.com";
        jdbcTemplate.update("INSERT INTO \"ClientEmailOptOut\" (\"profileId\", email) VALUES (?, ?)",
                s.profile().getId(), optedOut);
        follow(s, optedOut, cut, true, false);
        assertTrue(guestSubscriptionService.subscribersOf(List.of(cut.getId()), "https://portal.example/r/x").stream()
                        .map(ClientRecipient::email).noneMatch(optedOut::equals),
                "dropped from the update recipients despite its verified subscription");

        decision(link, head, "APPROVE", null, optedOut).andExpect(status().isOk());
        mockMvc.perform(post(SHARE + link.getSlug() + "/subscribe/request-pin").with(csrf())
                        .header("X-Forwarded-For", ip()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + optedOut + "\"}"))
                .andExpect(status().isOk());

        settled(s.task(), ClientMessageKind.APPROVAL_RECORDED, 0);
        assertTrue(deliveries(s.task(), ClientMessageKind.APPROVAL_RECORDED).stream()
                .noneMatch(d -> optedOut.equals(d.getRecipientKey())), "no confirmation of the approval either");
        verify(emailService, never()).sendGuestSubscriptionPin(eq(optedOut), anyString(), anyString(), any());
        verify(emailService, never()).sendClientMessageEmail(eq(optedOut), anyString(), anyList(), any(), any(), any(),
                any(), any());
        assertTrue(guestSubscriptionService.decisionConfirmationRecipient(optedOut, List.of(cut.getId()), null).isEmpty());

        // The same typed-name approval by an address that did NOT opt out still gets its PIN (the /r/ rule is unchanged).
        String stranger = "stranger-" + UUID.randomUUID() + "@example.com";
        decision(link, head, "APPROVE", null, stranger).andExpect(status().isOk());
        verify(emailService).sendGuestSubscriptionPin(eq(stranger), anyString(), anyString(), any());
    }

    /** R1 / AC17: Request changes on a Completed task — the note is kept, nothing moves, the client still hears back. */
    @Test
    void r1_requestChangesOnAClosedTask_isStillConfirmed() throws Exception {
        Scene s = scene(TaskStatusCatalog.COMPLETED, TaskKind.MEDIA, st -> st.setMoveOnClientChanges(true));
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = 'APPROVED' WHERE id = ?", s.task().getId());
        ReviewAsset cut = cut(s);
        ShareLink link = clientLink(s, cut);
        String subscriber = "sub-" + UUID.randomUUID() + "@example.com";
        follow(s, subscriber, cut, true, false);

        decision(link, cut.getCurrentVersionId(), "REQUEST_CHANGES", null, subscriber).andExpect(status().isOk());

        assertEquals(TaskStatusCatalog.COMPLETED, reload(s.task()).getStatus(), "R1: the status stays");
        assertEquals(Set.of("EMAIL|" + subscriber), keys(settled(s.task(), ClientMessageKind.FEEDBACK_RECEIVED, 1)));
        assertNoInternalStatusInClientEmails();
    }

    // ================================================================================ 11-8 / 11-9 in the portal

    /**
     * 11-8 / 11-9 in the portal: Approve and Request changes are confirmed at the portal link's VERIFIED notify email, with
     * the portal's unsubscribe page and no {@code /r/} link (the portal link cannot be rebuilt); a link without a verified
     * address confirms to nobody.
     */
    @Test
    void portalDecisions_reachThePortalNotifyEmail() throws Exception {
        Scene s = scene(TaskStatusCatalog.REVIEW_A5, TaskKind.MEDIA, st -> st.setMoveOnClientChanges(true));
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = 'AWAITING' WHERE id = ?", s.task().getId());
        Task second = extraTask(s, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        Task third = extraTask(s, TaskStatusCatalog.REVIEW_A5, "AWAITING");
        String owner = "owner-" + UUID.randomUUID() + "@brand.example";
        String verified = portalLink(s, owner, true);
        String unverified = portalLink(s, "other-" + UUID.randomUUID() + "@brand.example", false);

        portal(verified, s.task(), "approve", null).andExpect(status().isOk());
        portal(verified, second, "request-changes", "{\"feedback\":\"Shorter intro please\"}").andExpect(status().isOk());
        portal(unverified, third, "approve", null).andExpect(status().isOk());

        List<ClientMessageDelivery> approved = settled(s.task(), ClientMessageKind.APPROVAL_RECORDED, 1);
        assertEquals(Set.of("EMAIL|" + owner), keys(approved));
        assertNull(approved.get(0).getContactId());
        assertEquals(Set.of("EMAIL|" + owner), keys(settled(second, ClientMessageKind.FEEDBACK_RECEIVED, 1)));
        assertTrue(settled(third, ClientMessageKind.APPROVAL_RECORDED, 0).isEmpty(), "no verified address: nobody");
        verify(emailService).sendClientMessageEmail(eq(owner),
                eq("Your approval of \"" + s.task().getTitle() + "\" is recorded"), anyList(), any(),
                argThat(url -> url == null), any(), argThat(u -> u != null && u.contains("/share/notify/unsubscribe?token=")), any());
        assertNoInternalStatusInClientEmails();
    }

    // ================================================================================ fixtures

    /** A workspace whose brand has three invited contacts on the task: Anna (every channel), Bob (email), Wanda (WhatsApp). */
    private record Scene(Profile profile, Workspace ws, User admin, User editor, Client brand, Task task, ReviewFolder folder,
                         ClientContact anna, ClientContact bob, ClientContact wanda) {
    }

    private Scene scene(String status, TaskKind kind, Consumer<WorkspaceSettings> switches) {
        Profile profile = profileRepository.save(Profile.builder().name("Msg_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("Msg_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        AutomationSwitchesFixture.save(settingsRepository, ws.getId(), switches);
        User admin = member(ws, WorkspaceRole.ADMIN);
        User editor = member(ws, WorkspaceRole.MEMBER);
        Client brand = clientRepository.save(Client.builder().name("Northstar_" + UUID.randomUUID())
                .profileId(profile.getId()).status("ACTIVE").tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .brandKind(BrandKind.CLIENT).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
        Task task = taskRepository.save(Task.builder().title("Spring teaser " + UUID.randomUUID().toString().substring(0, 8))
                .workspaceId(ws.getId()).profileId(profile.getId()).clientId(brand.getId()).status(status).kind(kind)
                .assigneeId(editor.getId()).assignedById(admin.getId()).deadline(DEADLINE).value(BigDecimal.ZERO)
                .isArchived(false).isPenalized(false).version(0).build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder().workspaceId(ws.getId()).name("root").path("/")
                .depth(0).systemKey("root:" + UUID.randomUUID()).taskId(task.getId()).build());
        String tag = UUID.randomUUID().toString().substring(0, 8);
        ClientContact anna = contact(profile, brand, "Anna Nguyen", "anna." + tag + "@client.example", true,
                "+84901234567", WEBHOOK);
        ClientContact bob = contact(profile, brand, "Bob", "bob." + tag + "@client.example", true, null, null);
        ClientContact wanda = contact(profile, brand, "Wanda", "wanda." + tag + "@client.example", false,
                "+84907654321", null);
        Scene s = new Scene(profile, ws, admin, editor, brand, task, folder, anna, bob, wanda);
        for (ClientContact c : List.of(anna, bob, wanda)) {
            invite(s, c);
        }
        return s;
    }

    private Task extraTask(Scene s, String status, String clientReview) {
        Task task = taskRepository.save(Task.builder().title("Extra " + UUID.randomUUID().toString().substring(0, 8))
                .workspaceId(s.ws().getId()).profileId(s.profile().getId()).clientId(s.brand().getId()).status(status)
                .kind(TaskKind.MEDIA).assigneeId(s.editor().getId()).assignedById(s.admin().getId()).deadline(DEADLINE)
                .value(BigDecimal.ZERO).isArchived(false).isPenalized(false).version(0).build());
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = ? WHERE id = ?", clientReview, task.getId());
        return task;
    }

    private User member(Workspace ws, WorkspaceRole role) {
        String username = "msg_" + UUID.randomUUID();
        User user = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId())
                .role(role).build());
        return user;
    }

    private ClientContact contact(Profile profile, Client brand, String name, String email, boolean emailOn,
                                  String phone, String webhook) {
        return contactRepository.saveAndFlush(ClientContact.builder().profileId(profile.getId()).clientId(brand.getId())
                .name(name).email(email.toLowerCase()).phoneE164(phone)
                .slackWebhookEncrypted(webhook == null ? null : encryption.encryptToken(webhook))
                .slackWebhookLast4(webhook == null ? null : webhook.substring(webhook.length() - 4))
                .emailEnabled(emailOn).whatsappEnabled(phone != null).slackEnabled(webhook != null)
                .emailUnsubscribeToken(UUID.randomUUID().toString()).build());
    }

    /** Share -> Invite client, written straight to the table (the invite API and its INVITE message are W5-C's tests). */
    private void invite(Scene s, ClientContact contact) {
        String token = ClientContactLinks.newToken();
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> inviteRepository.insertIfNoLiveInvite(
                UUID.randomUUID().toString(), s.ws().getId(), contact.getId(), s.task().getId(),
                ClientContactLinks.hash(token), encryption.encryptToken(token), s.admin().getId(), LocalDateTime.now()));
    }

    /** The raw personal-link token of a contact's live invite — what their message carries. */
    private String tokenOf(Scene s, ClientContact contact) {
        return encryption.decryptToken(inviteRepository.findByWorkspaceIdAndTaskIdAndContactIdAndRevokedAtIsNull(
                s.ws().getId(), s.task().getId(), contact.getId()).orElseThrow().getTokenEncrypted());
    }

    /** Opens the personal link (a NEW guest session each time) and returns the session's bearer token. */
    private String guestTokenOf(String personalToken) throws Exception {
        String body = mockMvc.perform(post("/api/v1/client-invites/open").header("X-Forwarded-For", ip())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"" + personalToken + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READY"))
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.data.guestToken");
    }

    /** An output of the task, v1 READY as its head. */
    private ReviewAsset cut(Scene s) {
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder().folderId(s.folder().getId()).workspaceId(s.ws().getId())
                .taskId(s.task().getId()).name("out_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(s.editor().getId()).build());
        ReviewVersion v1 = versionRepository.save(ReviewVersion.builder().assetId(asset.getId()).versionNumber(1)
                .workspaceId(s.ws().getId()).fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(s.editor().getId()).build());
        asset.setCurrentVersionId(v1.getId());
        return assetRepository.save(asset);
    }

    /** The task's client link (what Approve &amp; send creates), showing {@code cuts}. */
    private ShareLink clientLink(Scene s, ReviewAsset... cuts) {
        ShareLink link = shareLinkRepository.save(ShareLink.builder().slug("s-" + UUID.randomUUID())
                .workspaceId(s.ws().getId()).taskId(s.task().getId()).name("CLIENT_BOARD").createdById(s.admin().getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true).showAllVersions(false).build());
        for (ReviewAsset cut : cuts) {
            shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), link.getId(), cut.getId());
        }
        return link;
    }

    /** The task went to the client {@code at} (T2 counts comments after the last move into A5). */
    private void sentEarlier(Scene s, LocalDateTime at) {
        jdbcTemplate.update("UPDATE \"Task\" SET \"clientReview\" = 'AWAITING' WHERE id = ?", s.task().getId());
        historyRepository.save(TaskStatusHistory.builder().taskId(s.task().getId())
                .fromStatus(TaskStatusCatalog.REVIEW_A2).toStatus(TaskStatusCatalog.REVIEW_A5)
                .changedByUserId(s.admin().getId()).source(TaskStatusHistory.Source.INTERNAL)
                .trigger(TaskStatusHistory.Trigger.GUIDED_BUTTON).actorType(TaskStatusHistory.ActorType.USER)
                .createdAt(at).build());
    }

    /** A {@code /r/} subscriber of {@code cut}: verified (or still waiting for the PIN), maybe unsubscribed since. */
    private void follow(Scene s, String email, ReviewAsset cut, boolean verified, boolean unsubscribed) {
        ShareLink staffLink = shareLinkRepository.save(ShareLink.builder().slug(UUID.randomUUID().toString())
                .workspaceId(s.ws().getId()).createdById(s.admin().getId()).build());
        guestSubscriptionRepository.save(GuestSubscription.builder().email(email).assetId(cut.getId())
                .shareLinkId(staffLink.getId()).verifiedAt(verified ? LocalDateTime.now() : null)
                .unsubscribedAt(unsubscribed ? LocalDateTime.now() : null)
                .unsubscribeToken(UUID.randomUUID().toString()).build());
    }

    /** A portal link of the scene's brand, with its notify email verified or not. Returns the raw token. */
    private String portalLink(Scene s, String notifyEmail, boolean verified) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        clientShareLinkRepository.save(ClientShareLink.builder().tokenHash(PortalTokenHasher.hash(raw))
                .clientId(s.brand().getId()).profileId(s.profile().getId()).canApprove(true)
                .notifyEmail(notifyEmail).notifyEmailVerifiedAt(verified ? LocalDateTime.now() : null)
                .notifyEmailUnsubToken(UUID.randomUUID().toString().replace("-", ""))
                .createdAt(LocalDateTime.now()).build());
        return raw;
    }

    // ================================================================================ requests

    private ResultActions decide(User user, ReviewAsset asset, String statusId) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("statusId", statusId);
        return mockMvc.perform(put("/api/v1/review/assets/" + asset.getId() + "/status").with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions confirmFix(User user, ReviewAsset asset) throws Exception {
        return mockMvc.perform(post("/api/v1/review/assets/" + asset.getId() + "/confirm-fix").with(csrf())
                .header("Authorization", bearer(user)));
    }

    private ResultActions move(User user, Task task, String status) throws Exception {
        return mockMvc.perform(patch("/api/v1/tasks/" + task.getId() + "/status").with(csrf())
                .header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", status, "version", reload(task).getVersion()))));
    }

    /** A client comment on {@code /r/}: through a session ({@code guestToken}) or under a typed identity. Returns its id. */
    private String comment(ShareLink link, String versionId, String text, String guestToken, String typedEmail)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("versionId", versionId);
        body.put("body", text);
        if (typedEmail != null) {
            body.put("guestName", "Client");
            body.put("guestEmail", typedEmail);
        }
        var request = post(SHARE + link.getSlug() + "/comments").with(csrf()).header("X-Forwarded-For", ip())
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        if (guestToken != null) {
            request = request.header("X-Guest-Token", guestToken);
        }
        String response = mockMvc.perform(request).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.data.id");
    }

    private ResultActions decision(ShareLink link, String versionId, String decision, String guestToken,
                                   String typedEmail) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("versionId", versionId);
        body.put("decision", decision);
        if (typedEmail != null) {
            body.put("guestName", "Client");
            body.put("guestEmail", typedEmail);
        }
        var request = post(SHARE + link.getSlug() + "/decision").with(csrf()).header("X-Forwarded-For", ip())
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        if (guestToken != null) {
            request = request.header("X-Guest-Token", guestToken);
        }
        return mockMvc.perform(request);
    }

    private ResultActions portal(String token, Task task, String action, String json) throws Exception {
        var request = post("/api/v1/portal/share/" + token + "/tasks/" + task.getId() + "/" + action)
                .header("X-Forwarded-For", ip());
        if (json != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mockMvc.perform(request);
    }

    /** One T2 sweep: every due window fired on its own (the job's body). */
    private void runReopen() {
        for (ClientFeedbackReopenService.Window window : reopenService.dueWindows(500)) {
            reopenService.reopen(window);
        }
    }

    // ================================================================================ reading back

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private ShareLink liveClientLink(Task task) {
        return shareLinkRepository.findByTaskIdAndNameAndRevokedAtIsNull(task.getId(), "CLIENT_BOARD")
                .orElseThrow(() -> new AssertionError("no live client link"));
    }

    private List<ClientMessageDelivery> deliveries(Task task, ClientMessageKind kind) {
        return deliveryRepository.findByWorkspaceIdAndTaskIdOrderByCreatedAtAscIdAsc(task.getWorkspaceId(), task.getId())
                .stream().filter(d -> d.getKind() == kind).toList();
    }

    /**
     * The messages are sent after commit, off the request thread: wait (bounded) for {@code expected} finished deliveries,
     * then a little longer, so a second message that should NOT exist would have shown up too.
     */
    private List<ClientMessageDelivery> settled(Task task, ClientMessageKind kind, int expected) throws InterruptedException {
        long until = System.currentTimeMillis() + 15_000;
        List<ClientMessageDelivery> rows = deliveries(task, kind);
        while (System.currentTimeMillis() < until
                && (rows.size() < expected || rows.stream().anyMatch(d -> d.getStatus() == ClientDeliveryStatus.PENDING))) {
            Thread.sleep(100);
            rows = deliveries(task, kind);
        }
        Thread.sleep(400);
        return deliveries(task, kind);
    }

    /** "CHANNEL|recipientKey" of each delivery. */
    private static Set<String> keys(List<ClientMessageDelivery> rows) {
        return rows.stream().map(d -> d.getChannel() + "|" + d.getRecipientKey()).collect(Collectors.toSet());
    }

    /**
     * §4/§12, 11-17: no client email printed an internal status name (the Vietnamese statuses — "Revision" is English and
     * spelled "revision"/"revised" in client copy, so only the non-ASCII names are checked).
     */
    private void assertNoInternalStatusInClientEmails() {
        List<String> internal = TaskStatusCatalog.VALID.stream().filter(name -> !name.chars().allMatch(c -> c < 128)).toList();
        int seen = 0;
        for (Invocation invocation : Mockito.mockingDetails(emailService).getInvocations()) {
            if (!invocation.getMethod().getName().equals("sendClientMessageEmail")) {
                continue;
            }
            seen++;
            Object[] args = invocation.getArguments();
            @SuppressWarnings("unchecked")
            String text = String.join("\n", String.valueOf(args[1]), String.join("\n", (List<String>) args[2]),
                    String.valueOf(args[3]), String.valueOf(args[5]));
            for (String name : internal) {
                assertFalse(text.contains(name), () -> "a client email printed '" + name + "': " + text);
            }
        }
        assertTrue(seen > 0, "some client email was checked");
    }

    // ================================================================================ small things

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private static String ip() {
        return "198.51.100." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1);
    }

    private static LocalDateTime minutesAgo(long minutes) {
        return LocalDateTime.now().minusMinutes(minutes).withNano(0);
    }
}
