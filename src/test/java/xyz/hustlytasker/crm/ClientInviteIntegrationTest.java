package xyz.hustlytasker.crm;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import xyz.hustlytasker.auth.service.EmailDeliveryException;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.BrandKind;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.clientchannel.api.ClientChannel;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.clientchannel.api.ClientMessenger;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.api.ClientRecipientDirectory;
import xyz.hustlytasker.clientchannel.entity.ClientDeliveryStatus;
import xyz.hustlytasker.clientchannel.entity.ClientMessageDelivery;
import xyz.hustlytasker.clientchannel.repository.ClientMessageDeliveryRepository;
import xyz.hustlytasker.crm.entity.ClientContact;
import xyz.hustlytasker.crm.entity.ClientInvite;
import xyz.hustlytasker.crm.repository.ClientContactRepository;
import xyz.hustlytasker.crm.repository.ClientInviteRepository;
import xyz.hustlytasker.crm.repository.ClientInviteSessionRepository;
import xyz.hustlytasker.integration.service.TokenEncryptionService;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.GuestSessionRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import xyz.hustlytasker.support.AbstractEmailServiceSpyIntegrationTest;

/**
 * W5-C — personal invite links and the client channel layer against real Postgres (V73):
 * invite create / reuse / revoke and its permissions; the INVITE message on every enabled channel through the mocks
 * (email via the mocked EmailService, WhatsApp + Slack MOCKED — nothing leaves the test); delivery dedupe; a failing
 * channel recorded FAILED without failing the invite; the personal link with and without a live client link (R5); revoked
 * invite / archived contact / unknown token refused alike; the session carries the contact's identity and is ended by a
 * revoke; the recipient directory W5-D uses.
 */
class ClientInviteIntegrationTest extends AbstractEmailServiceSpyIntegrationTest {
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;




    private static final String WEBHOOK = "https://hooks.slack.com/services/T0001/B0002/abcdWXYZ";


    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private TokenEncryptionService encryption;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private GuestSessionRepository guestSessionRepository;
    @Autowired private ClientContactRepository contactRepository;
    @Autowired private ClientInviteRepository inviteRepository;
    @Autowired private ClientInviteSessionRepository inviteSessionRepository;
    @Autowired private ClientMessageDeliveryRepository deliveryRepository;
    @Autowired private ClientRecipientDirectory directory;
    @Autowired private ClientMessenger messenger;

    // ================================================================================ fixtures

    /**
     * An agency with brand "Northstar" and its projects Spring / Autumn, a task on Spring at A5, and four contacts:
     * Anna (brand-wide, every channel), Bob (Spring, email only), Carl (Autumn) and Dave (another brand).
     */
    private record Scene(Workspace ws, Profile profile, User admin, User editor, Client brand, Client spring, Task task,
                         ClientContact anna, ClientContact bob, ClientContact carl, ClientContact dave) {
    }

    private Scene scene() {
        Profile profile = profileRepository.save(Profile.builder().name("Invites_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("Invites_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = member(ws, WorkspaceRole.ADMIN);
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId())
                .role(ProfileRole.ADMIN).build());
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), admin.getId(), "EDIT_BRIEF");
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), admin.getId(), "EDIT_LINKS");
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), admin.getId(), "EDIT_CONTACTS");
        User editor = member(ws, WorkspaceRole.MEMBER);
        Client brand = client(profile, "Northstar", null, BrandKind.CLIENT);
        Client spring = client(profile, "Spring", brand.getId(), BrandKind.CLIENT);
        Client autumn = client(profile, "Autumn", brand.getId(), BrandKind.CLIENT);
        Client lumen = client(profile, "Lumen", null, BrandKind.CLIENT);
        Task task = task(ws, spring, editor, admin);
        ClientContact anna = contact(ws, profile, brand, null, "Anna Nguyen", "Anna." + UUID.randomUUID().toString().substring(0, 8) + "@Client.Example", "+84901234567", WEBHOOK);
        ClientContact bob = contact(ws, profile, brand, spring.getId(), "Bob", "bob@client.example", null, null);
        ClientContact carl = contact(ws, profile, brand, autumn.getId(), "Carl", "carl@client.example", null, null);
        ClientContact dave = contact(ws, profile, lumen, null, "Dave", "dave@lumen.example", null, null);
        return new Scene(ws, profile, admin, editor, brand, spring, task, anna, bob, carl, dave);
    }

    private User member(Workspace ws, WorkspaceRole role) {
        String username = "inv_" + UUID.randomUUID();
        User user = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId())
                .role(role).build());
        return user;
    }

    private Client client(Profile profile, String name, Integer parentId, BrandKind kind) {
        return clientRepository.save(Client.builder().name(name + "_" + UUID.randomUUID()).profileId(profile.getId())
                .parentId(parentId).status("ACTIVE").tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .brandKind(kind).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private Task task(Workspace ws, Client client, User editor, User admin) {
        return taskRepository.save(Task.builder().title("Spring teaser " + UUID.randomUUID().toString().substring(0, 6))
                .status(TaskStatusCatalog.REVIEW_A5).kind(TaskKind.MEDIA).workspaceId(ws.getId())
                .clientId(client == null ? null : client.getId())
                .assigneeId(editor.getId()).assignedById(admin.getId())
                .deadline(LocalDateTime.now().plusDays(2).withNano(0)).value(BigDecimal.ZERO)
                .isArchived(false).version(0).build());
    }

    /** Saved straight through the repository — the directory's own API is tested in ClientContactIntegrationTest. */
    private ClientContact contact(Workspace ws, Profile profile, Client brand, Integer projectId, String name, String email,
                                  String phone, String webhook) {
        return contactRepository.saveAndFlush(ClientContact.builder().workspaceId(ws.getId()).profileId(profile.getId()).clientId(brand.getId())
                .projectId(projectId).name(name).email(email == null ? null : email.toLowerCase())
                .phoneE164(phone)
                .slackWebhookEncrypted(webhook == null ? null : encryption.encryptToken(webhook))
                .slackWebhookLast4(webhook == null ? null : webhook.substring(webhook.length() - 4))
                .emailEnabled(email != null).whatsappEnabled(phone != null).slackEnabled(webhook != null)
                .emailUnsubscribeToken(UUID.randomUUID().toString()).build());
    }

    /** The task's client link (what Approve & send creates): v1 READY on a live CLIENT_BOARD. Returns the link. */
    private ShareLink sendToClient(Scene s) {
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder().workspaceId(s.ws().getId()).name("root")
                .path("/").depth(0).systemKey("root:" + UUID.randomUUID()).taskId(s.task().getId()).build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder().folderId(folder.getId()).workspaceId(s.ws().getId())
                .taskId(s.task().getId()).name("cut_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(s.editor().getId()).build());
        ReviewVersion v1 = versionRepository.save(ReviewVersion.builder().assetId(asset.getId()).versionNumber(1)
                .workspaceId(s.ws().getId()).fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY).reviewState(ReviewState.AWAITING_REVIEW)
                .uploaderId(s.editor().getId()).build());
        asset.setCurrentVersionId(v1.getId());
        assetRepository.save(asset);
        ShareLink link = shareLinkRepository.save(ShareLink.builder().slug("s-" + UUID.randomUUID())
                .workspaceId(s.ws().getId()).taskId(s.task().getId()).name("CLIENT_BOARD").createdById(s.admin().getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true).showAllVersions(false).build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), link.getId(), asset.getId());
        return link;
    }

    private String auth(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private ResultActions invite(Scene s, User caller, ClientContact... contacts) throws Exception {
        StringBuilder ids = new StringBuilder();
        for (ClientContact c : contacts) {
            ids.append(ids.isEmpty() ? "" : ",").append('"').append(c.getId()).append('"');
        }
        return mockMvc.perform(post("/api/v1/tasks/" + s.task().getId() + "/client-invites").with(csrf())
                .header("Authorization", auth(caller)).contentType("application/json")
                .content("{\"contactIds\":[" + ids + "]}"));
    }

    private ClientInvite liveInvite(Scene s, ClientContact contact) {
        return inviteRepository.findByWorkspaceIdAndTaskIdAndContactIdAndRevokedAtIsNull(s.ws().getId(),
                s.task().getId(), contact.getId()).orElseThrow();
    }

    /** The raw token of an invite — what the contact received in their message. */
    private String tokenOf(ClientInvite invite) {
        return encryption.decryptToken(invite.getTokenEncrypted());
    }

    private ResultActions open(String token) throws Exception {
        return mockMvc.perform(post("/api/v1/client-invites/open")
                .header("X-Forwarded-For", "198.51.100." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1))
                .contentType("application/json").content("{\"token\":\"" + token + "\"}"));
    }

    /** The INVITE is sent off the request thread: wait for its delivery rows (bounded). */
    private List<ClientMessageDelivery> awaitDeliveries(Scene s, String eventKey, int expected) throws InterruptedException {
        Supplier<List<ClientMessageDelivery>> read = () ->
                deliveryRepository.findByWorkspaceIdAndEventKeyOrderByCreatedAtAscIdAsc(s.ws().getId(), eventKey);
        long until = System.currentTimeMillis() + 15_000;
        List<ClientMessageDelivery> rows = read.get();
        while (System.currentTimeMillis() < until
                && (rows.size() < expected || rows.stream().anyMatch(d -> d.getStatus() == ClientDeliveryStatus.PENDING))) {
            Thread.sleep(100);
            rows = read.get();
        }
        return rows;
    }

    // ================================================================================ invites

    @Test
    void invite_createReuseRevoke_listWithoutAnyToken() throws Exception {
        Scene s = scene();
        String body = invite(s, s.admin(), s.anna(), s.bob())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].contactName").value("Anna Nguyen"))
                .andExpect(jsonPath("$.data[0].reused").value(false))
                .andExpect(jsonPath("$.data[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.data[0].channels.length()").value(3))
                .andExpect(jsonPath("$.data[1].contactName").value("Bob"))
                .andExpect(jsonPath("$.data[1].channels[0]").value("EMAIL"))
                .andReturn().getResponse().getContentAsString();
        assertFalse(body.contains("/r/i/") || body.contains("token"), "no token or link in a staff response: " + body);
        String annaInvite = JsonPath.read(body, "$.data[0].id");
        String bobInvite = JsonPath.read(body, "$.data[1].id");

        ClientInvite stored = inviteRepository.findById(annaInvite).orElseThrow();
        String token = tokenOf(stored);
        assertNotEquals(token, stored.getTokenHash());
        assertFalse(stored.getTokenEncrypted().contains(token), "never stored in plain text");

        // Inviting Anna again reuses her live invite: same id, same link.
        invite(s, s.admin(), s.anna())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(annaInvite))
                .andExpect(jsonPath("$.data[0].reused").value(true));
        assertEquals(token, tokenOf(liveInvite(s, s.anna())));

        mockMvc.perform(delete("/api/v1/tasks/" + s.task().getId() + "/client-invites/" + bobInvite).with(csrf())
                        .header("Authorization", auth(s.admin())))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/tasks/" + s.task().getId() + "/client-invites/" + bobInvite).with(csrf())
                        .header("Authorization", auth(s.admin())))
                .andExpect(status().isOk()); // idempotent
        mockMvc.perform(get("/api/v1/tasks/" + s.task().getId() + "/client-invites").header("Authorization", auth(s.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[1].status").value("REVOKED"))
                .andExpect(jsonPath("$.data[1].revokedAt").exists());

        // A revoked invite does not block a new one: Bob gets a fresh link.
        invite(s, s.admin(), s.bob())
                .andExpect(jsonPath("$.data[0].reused").value(false))
                .andExpect(jsonPath("$.data[0].id").value(org.hamcrest.Matchers.not(bobInvite)));
    }

    @Test
    void invite_refusals_ineligibleContacts_brandRules_andPermissions() throws Exception {
        Scene s = scene();
        invite(s, s.admin(), s.carl()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1588));
        invite(s, s.admin(), s.dave()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1588));
        mockMvc.perform(post("/api/v1/tasks/" + s.task().getId() + "/client-invites").with(csrf())
                        .header("Authorization", auth(s.admin())).contentType("application/json")
                        .content("{\"contactIds\":[\"" + UUID.randomUUID() + "\"]}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1580));
        s.bob().setArchivedAt(LocalDateTime.now());
        contactRepository.saveAndFlush(s.bob());
        invite(s, s.admin(), s.bob()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1588));

        // Editors never invite (403); another agency's admin cannot even see the task (404).
        invite(s, s.editor(), s.anna()).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/tasks/" + s.task().getId() + "/client-invites").header("Authorization", auth(s.editor())))
                .andExpect(status().isForbidden());
        Scene other = scene();
        invite(s, other.admin(), s.anna()).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1125));

        // A task with no brand, and an agency-internal brand, have no client to invite.
        Task noBrand = task(s.ws(), null, s.editor(), s.admin());
        mockMvc.perform(post("/api/v1/tasks/" + noBrand.getId() + "/client-invites").with(csrf())
                        .header("Authorization", auth(s.admin())).contentType("application/json")
                        .content("{\"contactIds\":[\"" + s.anna().getId() + "\"]}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1589));
        Client internal = client(s.profile(), "Our own reel", null, BrandKind.INTERNAL);
        ClientContact colleague = contact(s.ws(), s.profile(), internal, null, "Colleague", "c@agency.example", null, null);
        Task internalTask = task(s.ws(), internal, s.editor(), s.admin());
        mockMvc.perform(post("/api/v1/tasks/" + internalTask.getId() + "/client-invites").with(csrf())
                        .header("Authorization", auth(s.admin())).contentType("application/json")
                        .content("{\"contactIds\":[\"" + colleague.getId() + "\"]}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1590));

        assertTrue(inviteRepository.findByWorkspaceIdAndTaskIdOrderByCreatedAtAscIdAsc(s.ws().getId(), s.task().getId())
                .isEmpty());
    }

    // ================================================================================ INVITE message

    @Test
    void inviteMessage_everyEnabledChannel_throughTheMocks_onceEach_newChannelsOnlyOnReinvite() throws Exception {
        Scene s = scene();
        invite(s, s.admin(), s.anna(), s.bob()).andExpect(status().isOk());
        String annaKey = "client-invite:" + liveInvite(s, s.anna()).getId();
        String bobKey = "client-invite:" + liveInvite(s, s.bob()).getId();

        List<ClientMessageDelivery> anna = awaitDeliveries(s, annaKey, 3);
        assertEquals(3, anna.size(), anna.toString());
        assertTrue(anna.stream().allMatch(d -> d.getStatus() == ClientDeliveryStatus.MOCKED), "local = mocks only");
        assertTrue(anna.stream().allMatch(d -> d.getKind() == ClientMessageKind.INVITE));
        Map<ClientChannel, String> keys = new java.util.EnumMap<>(ClientChannel.class);
        anna.forEach(d -> keys.put(d.getChannel(), d.getRecipientKey()));
        assertEquals(s.anna().getEmail(), keys.get(ClientChannel.EMAIL));
        assertTrue(s.anna().getEmail().startsWith("anna.") && s.anna().getEmail().endsWith("@client.example"), "lower-cased");
        assertEquals("+84901234567", keys.get(ClientChannel.WHATSAPP));
        assertEquals(s.anna().getId(), keys.get(ClientChannel.SLACK), "Slack keyed by contact, never by the webhook");
        assertTrue(anna.stream().allMatch(d -> s.task().getId().equals(d.getTaskId())));
        assertEquals(1, awaitDeliveries(s, bobKey, 1).size());

        // The email itself: English, the personal link as the button, an unsubscribe link of the contact.
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> action = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> unsubscribe = ArgumentCaptor.forClass(String.class);
        verify(emailService, timeout(5000)).sendClientMessageEmail(eq(s.anna().getEmail()), subject.capture(), anyList(),
                eq("Open the review"), action.capture(), anyString(), unsubscribe.capture(), any());
        assertTrue(subject.getValue().endsWith("invited you to review \"" + s.task().getTitle() + "\""), subject.getValue());
        assertEquals("http://localhost:3000/r/i/" + tokenOf(liveInvite(s, s.anna())), action.getValue());
        assertTrue(unsubscribe.getValue().contains("/r/contact-unsubscribe?token=" + s.anna().getEmailUnsubscribeToken()));

        // Re-inviting sends nothing new... until the agency enables another channel for Bob: only that one goes.
        invite(s, s.admin(), s.anna(), s.bob()).andExpect(status().isOk());
        Thread.sleep(500);
        assertEquals(3, awaitDeliveries(s, annaKey, 3).size());
        s.bob().setPhoneE164("+14155550123");
        s.bob().setWhatsappEnabled(true);
        contactRepository.saveAndFlush(s.bob());
        invite(s, s.admin(), s.bob()).andExpect(status().isOk());
        List<ClientMessageDelivery> bob = awaitDeliveries(s, bobKey, 2);
        assertEquals(List.of(ClientChannel.EMAIL, ClientChannel.WHATSAPP), bob.stream().map(ClientMessageDelivery::getChannel).toList());
    }

    @Test
    void aFailingChannel_isRecordedFailed_andNeitherTheInviteNorTheOtherChannelsFail() throws Exception {
        Scene s = scene();
        doThrow(new EmailDeliveryException("Gửi email CLIENT_MESSAGE tới anna@client.example thất bại: 422", null))
                .when(emailService).sendClientMessageEmail(anyString(), anyString(), anyList(), any(), any(), any(),
                        anyString(), any());

        invite(s, s.admin(), s.anna()).andExpect(status().isOk());

        List<ClientMessageDelivery> rows = awaitDeliveries(s, "client-invite:" + liveInvite(s, s.anna()).getId(), 3);
        Map<ClientChannel, ClientMessageDelivery> byChannel = new java.util.EnumMap<>(ClientChannel.class);
        rows.forEach(d -> byChannel.put(d.getChannel(), d));
        assertEquals(ClientDeliveryStatus.FAILED, byChannel.get(ClientChannel.EMAIL).getStatus());
        assertTrue(byChannel.get(ClientChannel.EMAIL).getError().contains("422"), byChannel.get(ClientChannel.EMAIL).getError());
        assertEquals(ClientDeliveryStatus.MOCKED, byChannel.get(ClientChannel.WHATSAPP).getStatus());
        assertEquals(ClientDeliveryStatus.MOCKED, byChannel.get(ClientChannel.SLACK).getStatus());
        assertEquals(1, inviteRepository.findByWorkspaceIdAndTaskIdOrderByCreatedAtAscIdAsc(s.ws().getId(),
                s.task().getId()).size(), "the invite itself stands");
    }

    @Test
    void messenger_atMostOncePerPersonPerChannelPerEvent_acrossCalls() {
        Scene s = scene();
        ClientMessage ready = ClientMessage.builder().kind(ClientMessageKind.READY_FOR_REVIEW).workspaceId(s.ws().getId())
                .taskId(s.task().getId()).taskTitle(s.task().getTitle())
                .clientLabel(TaskStatusCatalog.clientLabel(TaskStatusCatalog.REVIEW_A5))
                .link("http://localhost:3000/r/some-slug").eventKey("ready:" + s.task().getId() + ":1").build();
        ClientRecipient subscriber = ClientRecipient.emailOnly("Guest", "ANNA@client.example", null, "http://u/x");

        messenger.send(ready, directory.recipientsForTask(s.task().getId())); // nobody invited yet: nothing
        assertTrue(deliveryRepository.findByWorkspaceIdAndEventKeyOrderByCreatedAtAscIdAsc(s.ws().getId(),
                ready.eventKey()).isEmpty());

        messenger.send(ready, List.of(subscriber, subscriber));
        messenger.send(ready, List.of(subscriber));
        List<ClientMessageDelivery> rows = deliveryRepository.findByWorkspaceIdAndEventKeyOrderByCreatedAtAscIdAsc(
                s.ws().getId(), ready.eventKey());
        assertEquals(1, rows.size());
        assertEquals("anna@client.example", rows.getFirst().getRecipientKey());
        assertEquals(ClientDeliveryStatus.MOCKED, rows.getFirst().getStatus());
        assertNull(rows.getFirst().getContactId());
    }

    // ================================================================================ opening a personal link

    @Test
    void personalLink_withoutALiveClientLink_isNothingToReview_noContent_noSession() throws Exception {
        Scene s = scene();
        invite(s, s.admin(), s.anna()).andExpect(status().isOk());
        String token = tokenOf(liveInvite(s, s.anna()));
        long sessionsBefore = guestSessionRepository.count();

        String body = open(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("NOTHING_TO_REVIEW"))
                .andExpect(jsonPath("$.data.name").value("Anna Nguyen"))
                .andExpect(jsonPath("$.data.slug").doesNotExist())
                .andExpect(jsonPath("$.data.guestToken").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertFalse(body.contains(s.task().getTitle()), "no task content before it was sent (R5): " + body);
        assertEquals(sessionsBefore, guestSessionRepository.count());
        assertNotNull(liveInvite(s, s.anna()).getLastOpenedAt());

        // Sent, then a new cut revoked the link (V7): back to "nothing to review", never the old content.
        ShareLink link = sendToClient(s);
        open(token).andExpect(jsonPath("$.data.status").value("READY"));
        shareLinkRepository.setRevoked(link.getId(), LocalDateTime.now(), LocalDateTime.now());
        open(token).andExpect(jsonPath("$.data.status").value("NOTHING_TO_REVIEW"))
                .andExpect(jsonPath("$.data.slug").doesNotExist());
    }

    @Test
    void personalLink_landsOnTheShare_asTheContact_noTypedIdentity_noPin() throws Exception {
        Scene s = scene();
        ShareLink link = sendToClient(s);
        invite(s, s.admin(), s.anna()).andExpect(status().isOk());

        String body = open(tokenOf(liveInvite(s, s.anna())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READY"))
                .andExpect(jsonPath("$.data.slug").value(link.getSlug()))
                .andExpect(jsonPath("$.data.name").value("Anna Nguyen"))
                .andExpect(jsonPath("$.data.email").value(s.anna().getEmail()))
                .andExpect(jsonPath("$.data.unlockToken").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String guestToken = JsonPath.read(body, "$.data.guestToken");

        // The share opens, and a comment through this session carries the contact's identity — no name/email typed.
        mockMvc.perform(get("/api/v1/review/share/" + link.getSlug() + "/gate"))
                .andExpect(jsonPath("$.data.status").value("OK"));
        String versionId = assetRepository.findAll().stream().filter(a -> s.task().getId().equals(a.getTaskId()))
                .findFirst().orElseThrow().getCurrentVersionId();
        mockMvc.perform(post("/api/v1/review/share/" + link.getSlug() + "/comments").with(csrf())
                        .header("X-Guest-Token", guestToken)
                        .header("X-Forwarded-For", "198.51.100.77")
                        .contentType("application/json")
                        .content("{\"versionId\":\"" + versionId + "\",\"body\":\"Love it, shorter intro please\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.guestName").value("Anna Nguyen"));

        GuestSession session = guestSessionRepository.findAll().stream()
                .filter(g -> link.getId().equals(g.getShareLinkId())).findFirst().orElseThrow();
        assertEquals(s.anna().getEmail(), session.getEmail());
        assertNotNull(session.getEmailVerifiedAt(), "the agency entered the address: counted as verified");

        // W5-D can tell which contact acted: the session maps back to Anna, with her channels and personal link.
        ClientRecipient who = directory.recipientForGuestSession(session.getId()).orElseThrow();
        assertEquals(s.anna().getId(), who.contactId());
        assertEquals(Set.of(ClientChannel.EMAIL, ClientChannel.WHATSAPP, ClientChannel.SLACK), who.channels());
        assertEquals(WEBHOOK, who.slackWebhookUrl());
        assertEquals("http://localhost:3000/r/i/" + tokenOf(liveInvite(s, s.anna())), who.personalLink());
        assertTrue(inviteSessionRepository.findById(session.getId()).isPresent());
    }

    @Test
    void personalLink_openedAgain_isTheSamePerson_soTheirCommentsStayTheirs() throws Exception {
        Scene s = scene();
        ShareLink link = sendToClient(s);
        invite(s, s.admin(), s.anna(), s.bob()).andExpect(status().isOk());
        String firstOpen = JsonPath.read(open(tokenOf(liveInvite(s, s.anna())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.data.guestToken");
        String secondOpen = JsonPath.read(open(tokenOf(liveInvite(s, s.anna())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.data.guestToken");
        String bob = JsonPath.read(open(tokenOf(liveInvite(s, s.bob())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.data.guestToken");
        assertNotEquals(firstOpen, secondOpen, "each opening is a new session");
        String base = "/api/v1/review/share/" + link.getSlug();
        String versionId = assetRepository.findAll().stream().filter(a -> s.task().getId().equals(a.getTaskId()))
                .findFirst().orElseThrow().getCurrentVersionId();
        String created = mockMvc.perform(post(base + "/comments").with(csrf())
                        .header("X-Guest-Token", firstOpen)
                        .header("X-Forwarded-For", "198.51.100.78")
                        .contentType("application/json")
                        .content("{\"versionId\":\"" + versionId + "\",\"body\":\"Shorter intro\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String commentId = JsonPath.read(created, "$.data.id");

        mockMvc.perform(get(base + "/versions/" + versionId + "/comments").header("X-Guest-Token", secondOpen))
                .andExpect(jsonPath("$.data[0].mine").value(true));
        mockMvc.perform(get(base + "/versions/" + versionId + "/comments").header("X-Guest-Token", bob))
                .andExpect(jsonPath("$.data[0].mine").value(false));

        var edit = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(base + "/comments/" + commentId);
        mockMvc.perform(edit.with(csrf()).header("X-Guest-Token", secondOpen).header("X-Forwarded-For", "198.51.100.78")
                        .contentType("application/json").content("{\"body\":\"Shorter intro, please\"}"))
                .andExpect(status().isOk());
        var bobsEdit = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(base + "/comments/" + commentId);
        mockMvc.perform(bobsEdit.with(csrf()).header("X-Guest-Token", bob).header("X-Forwarded-For", "198.51.100.79")
                        .contentType("application/json").content("{\"body\":\"Not mine\"}"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void personalLink_contactWithoutEmail_andAPasswordLink_stillLandWithoutTypingAnything() throws Exception {
        Scene s = scene();
        ShareLink link = sendToClient(s);
        link = shareLinkRepository.findById(link.getId()).orElseThrow();
        link.setPasswordHash(passwordEncoder.encode("secret-pass"));
        shareLinkRepository.saveAndFlush(link);
        ClientContact phoneOnly = contact(s.ws(), s.profile(), s.brand(), null, "Phuong", null, "+84907654321", null);
        invite(s, s.admin(), phoneOnly).andExpect(status().isOk());

        String body = open(tokenOf(liveInvite(s, phoneOnly)))
                .andExpect(jsonPath("$.data.status").value("READY"))
                .andExpect(jsonPath("$.data.email").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String unlockToken = JsonPath.read(body, "$.data.unlockToken");
        assertNotNull(unlockToken);
        mockMvc.perform(get("/api/v1/review/share/" + link.getSlug() + "/content").header("X-Share-Unlock-Token", unlockToken))
                .andExpect(status().isOk());
        String linkId = link.getId();
        GuestSession session = guestSessionRepository.findAll().stream()
                .filter(g -> linkId.equals(g.getShareLinkId())).findFirst().orElseThrow();
        assertEquals("Phuong", session.getName());
        assertEquals("", session.getEmail());
        assertNull(session.getEmailVerifiedAt());
    }

    @Test
    void deadLinks_revokedInvite_archivedContact_unknownToken_allRefusedTheSame_andRevokeEndsTheSession() throws Exception {
        Scene s = scene();
        ShareLink link = sendToClient(s);
        invite(s, s.admin(), s.anna(), s.bob()).andExpect(status().isOk());
        ClientInvite annaInvite = liveInvite(s, s.anna());
        String annaToken = tokenOf(annaInvite);
        String bobToken = tokenOf(liveInvite(s, s.bob()));
        String guestToken = JsonPath.read(open(annaToken).andReturn().getResponse().getContentAsString(), "$.data.guestToken");
        String versionId = assetRepository.findAll().stream().filter(a -> s.task().getId().equals(a.getTaskId()))
                .findFirst().orElseThrow().getCurrentVersionId();

        mockMvc.perform(delete("/api/v1/tasks/" + s.task().getId() + "/client-invites/" + annaInvite.getId()).with(csrf())
                        .header("Authorization", auth(s.admin())))
                .andExpect(status().isOk());
        open(annaToken).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1591));
        // The session Anna's link opened is over too: her token no longer writes (and she typed no identity).
        mockMvc.perform(post("/api/v1/review/share/" + link.getSlug() + "/comments").with(csrf())
                        .header("X-Guest-Token", guestToken).header("X-Forwarded-For", "198.51.100.78")
                        .contentType("application/json")
                        .content("{\"versionId\":\"" + versionId + "\",\"body\":\"still here?\"}"))
                .andExpect(status().is4xxClientError());

        // Archiving Bob (through the API) kills his link the same way.
        mockMvc.perform(delete("/api/v1/workspaces/" + s.ws().getId() + "/crm/clients/" + s.brand().getId()
                        + "/contacts/" + s.bob().getId()).with(csrf()).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk());
        open(bobToken).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1591));

        open("not-a-real-token").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1591));

        // Neither is a recipient any more.
        assertTrue(directory.recipientsForTask(s.task().getId()).isEmpty());
    }

    // ================================================================================ W5 review fixes: taking access back

    /**
     * W5 review fix — a password-protected client link: the personal link's open minted an unlock (the contact never
     * learns the password) and V74 records which. Revoking the invite expires that unlock with the session, and so does
     * archiving the contact — before, the unlock stayed valid for 24h and let the person pass the password gate and act
     * under a typed name.
     */
    @Test
    void revokeAndArchive_alsoEndTheUnlockAPasswordLinkGave() throws Exception {
        Scene s = scene();
        ShareLink link = sendToClient(s);
        link = shareLinkRepository.findById(link.getId()).orElseThrow();
        link.setPasswordHash(passwordEncoder.encode("secret-pass"));
        shareLinkRepository.saveAndFlush(link);
        String slug = link.getSlug();
        invite(s, s.admin(), s.anna(), s.bob()).andExpect(status().isOk());
        ClientInvite annaInvite = liveInvite(s, s.anna());
        String annaUnlock = JsonPath.read(open(tokenOf(annaInvite)).andReturn().getResponse().getContentAsString(),
                "$.data.unlockToken");
        String bobUnlock = JsonPath.read(open(tokenOf(liveInvite(s, s.bob()))).andReturn().getResponse()
                .getContentAsString(), "$.data.unlockToken");
        content(slug, annaUnlock).andExpect(status().isOk());
        content(slug, bobUnlock).andExpect(status().isOk());
        assertTrue(inviteSessionRepository.findAll().stream().filter(r -> annaInvite.getId().equals(r.getInviteId()))
                .allMatch(r -> r.getShareLinkUnlockId() != null), "V74: the open's unlock is on record");

        mockMvc.perform(delete("/api/v1/tasks/" + s.task().getId() + "/client-invites/" + annaInvite.getId()).with(csrf())
                        .header("Authorization", auth(s.admin())))
                .andExpect(status().isOk());
        content(slug, annaUnlock).andExpect(status().is4xxClientError());
        content(slug, bobUnlock).andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/workspaces/" + s.ws().getId() + "/crm/clients/" + s.brand().getId()
                        + "/contacts/" + s.bob().getId()).with(csrf()).header("Authorization", auth(s.admin())))
                .andExpect(status().isOk());
        content(slug, bobUnlock).andExpect(status().is4xxClientError());
    }

    /**
     * W5 review fix — a contact narrowed to another project no longer fits the task (open and the messages already said
     * so); the session its link opened there ends too, and the link stops opening.
     */
    @Test
    void narrowingAContactToAnotherProject_endsWhatItsLinkOpenedOnTasksItNoLongerFits() throws Exception {
        Scene s = scene();
        ShareLink link = sendToClient(s);
        invite(s, s.admin(), s.bob()).andExpect(status().isOk());
        String bobToken = tokenOf(liveInvite(s, s.bob()));
        String guestToken = JsonPath.read(open(bobToken).andReturn().getResponse().getContentAsString(), "$.data.guestToken");
        comment(s, link, guestToken).andExpect(status().isCreated());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/v1/workspaces/" + s.ws().getId() + "/crm/clients/" + s.brand().getId() + "/contacts/"
                                + s.bob().getId())
                        .with(csrf()).header("Authorization", auth(s.admin())).contentType("application/json")
                        .content("{\"name\":\"Bob\",\"email\":\"bob@client.example\",\"emailEnabled\":true,\"projectId\":"
                                + s.carl().getProjectId() + "}"))
                .andExpect(status().isOk());

        comment(s, link, guestToken).andExpect(status().is4xxClientError());
        open(bobToken).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(1591));
    }

    /**
     * W5 review fix — the task's project moved under another brand: the old brand's contacts no longer belong on its
     * tasks, and the sessions their personal links opened there end.
     */
    @Test
    void movingTheTasksProjectToAnotherBrand_endsTheOldBrandsContactSessions() throws Exception {
        Scene s = scene();
        ShareLink link = sendToClient(s);
        invite(s, s.admin(), s.anna()).andExpect(status().isOk());
        String guestToken = JsonPath.read(open(tokenOf(liveInvite(s, s.anna()))).andReturn().getResponse()
                .getContentAsString(), "$.data.guestToken");
        comment(s, link, guestToken).andExpect(status().isCreated());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .patch("/api/v1/workspaces/" + s.ws().getId() + "/crm/clients/" + s.spring().getId() + "/move")
                        .with(csrf()).header("Authorization", auth(s.admin())).contentType("application/json")
                        .content("{\"parentId\":" + s.dave().getClientId() + "}"))
                .andExpect(status().isOk());

        comment(s, link, guestToken).andExpect(status().is4xxClientError());
        assertTrue(directory.recipientsForTask(s.task().getId()).isEmpty());
    }

    /**
     * W5 review fix — open and revoke are conditional UPDATEs on the invite row: an open that read the invite before a
     * revoke committed cannot claim it afterwards (0 rows, so it hands out nothing), and nothing writes revokedAt back.
     */
    @Test
    void anOpenThatReadTheInviteBeforeARevoke_cannotClaimItAfter() throws Exception {
        Scene s = scene();
        sendToClient(s);
        invite(s, s.admin(), s.anna()).andExpect(status().isOk());
        ClientInvite readByOpen = liveInvite(s, s.anna());
        assertNull(readByOpen.getRevokedAt());

        mockMvc.perform(delete("/api/v1/tasks/" + s.task().getId() + "/client-invites/" + readByOpen.getId()).with(csrf())
                        .header("Authorization", auth(s.admin())))
                .andExpect(status().isOk());

        assertEquals(0, inviteRepository.markOpenedIfLive(readByOpen.getId(), LocalDateTime.now()));
        ClientInvite now = inviteRepository.findById(readByOpen.getId()).orElseThrow();
        assertNotNull(now.getRevokedAt(), "still revoked");
        assertNull(now.getLastOpenedAt());
        assertEquals(0, inviteRepository.revokeIfLive(readByOpen.getId(), s.admin().getId(), LocalDateTime.now()),
                "a second revoke changes nothing");
        open(tokenOf(readByOpen)).andExpect(status().isNotFound());
    }

    private ResultActions content(String slug, String unlockToken) throws Exception {
        return mockMvc.perform(get("/api/v1/review/share/" + slug + "/content").header("X-Share-Unlock-Token", unlockToken));
    }

    private ResultActions comment(Scene s, ShareLink link, String guestToken) throws Exception {
        String versionId = assetRepository.findAll().stream().filter(a -> s.task().getId().equals(a.getTaskId()))
                .findFirst().orElseThrow().getCurrentVersionId();
        return mockMvc.perform(post("/api/v1/review/share/" + link.getSlug() + "/comments").with(csrf())
                .header("X-Guest-Token", guestToken)
                .header("X-Forwarded-For", "198.51.100." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1))
                .contentType("application/json")
                .content("{\"versionId\":\"" + versionId + "\",\"body\":\"a note\"}"));
    }

    // ================================================================================ directory (W5-D)

    @Test
    void directory_liveInvitesOnly_withRebuiltPersonalLinks_andOnlyTheChannelsThatCanCarry() throws Exception {
        Scene s = scene();
        invite(s, s.admin(), s.anna(), s.bob()).andExpect(status().isOk());

        List<ClientRecipient> recipients = directory.recipientsForTask(s.task().getId());
        assertEquals(List.of(s.anna().getId(), s.bob().getId()), recipients.stream().map(ClientRecipient::contactId).toList());
        ClientRecipient anna = recipients.getFirst();
        assertEquals("http://localhost:3000/r/i/" + tokenOf(liveInvite(s, s.anna())), anna.personalLink());
        assertTrue(anna.unsubscribeUrl().endsWith("/r/contact-unsubscribe?token=" + s.anna().getEmailUnsubscribeToken()));
        assertFalse(anna.toString().contains(WEBHOOK) || anna.toString().contains("/r/i/"), "secrets never printed");

        // Anna opts out of email: still a recipient, minus email.
        mockMvc.perform(post("/api/v1/client-contacts/unsubscribe").contentType("application/json")
                        .content("{\"token\":\"" + s.anna().getEmailUnsubscribeToken() + "\"}"))
                .andExpect(status().isOk());
        assertEquals(Set.of(ClientChannel.WHATSAPP, ClientChannel.SLACK),
                directory.recipientsForTask(s.task().getId()).getFirst().channels());

        // The task moves to another brand: the old brand's contacts no longer belong on it, anywhere.
        Task moved = taskRepository.findById(s.task().getId()).orElseThrow();
        moved.setClientId(client(s.profile(), "Elsewhere", null, BrandKind.CLIENT).getId());
        taskRepository.saveAndFlush(moved);
        assertTrue(directory.recipientsForTask(s.task().getId()).isEmpty());
        open(tokenOf(liveInvite(s, s.anna()))).andExpect(status().isNotFound());
        assertTrue(directory.recipientsForTask(UUID.randomUUID().toString()).isEmpty());
    }

    @Test
    void directory_unknownOrTypedNameSession_isNotAContact() {
        assertTrue(directory.recipientForGuestSession(UUID.randomUUID().toString()).isEmpty());
        assertTrue(directory.recipientForGuestSession(null).isEmpty());
    }

}
