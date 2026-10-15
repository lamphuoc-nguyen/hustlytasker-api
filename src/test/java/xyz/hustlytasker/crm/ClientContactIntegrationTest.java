package xyz.hustlytasker.crm;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.crm.entity.ClientContact;
import xyz.hustlytasker.crm.repository.ClientContactRepository;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * W5-C — the client contact directory against real Postgres (V73): CRUD, address validation (E.164, email, Slack webhook
 * SSRF), toggle-needs-address, the webhook encrypted at rest and masked in every response, project scoping, PII access
 * (editor 403, CLIENT user 403, another profile 404) and the public email opt-out.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ClientContactIntegrationTest {
    @Autowired org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;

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

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private ClientContactRepository contactRepository;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private record Fixture(Workspace workspace, Profile profile, User admin) {
    }

    private Fixture newFixture(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name("Contacts_" + tag + "_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("Contacts_" + tag + "_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
        User admin = member(ws, WorkspaceRole.ADMIN, UserRole.USER);
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), admin.getId(), "EDIT_BRIEF");
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), admin.getId(), "EDIT_LINKS");
        xyz.hustlytasker.support.TestAccess.grant(accessFixtureJdbc, ws.getId(), admin.getId(), "EDIT_CONTACTS");
        return new Fixture(ws, profile, admin);
    }

    private User member(Workspace ws, WorkspaceRole role, UserRole userRole) {
        String username = "contacts_" + UUID.randomUUID();
        User user = userRepository.save(User.builder().username(username).email(username + "@example.com")
                .role(userRole).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId())
                .role(role).build());
        return user;
    }

    private String auth(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private Client insertClient(String profileId, String name, Integer parentId) {
        return clientRepository.save(Client.builder()
                .name(name).profileId(profileId).parentId(parentId).status("ACTIVE")
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    private static String base(Fixture f, Integer clientId) {
        return "/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/" + clientId + "/contacts";
    }

    private ResultActions postContact(Fixture f, Integer clientId, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post(base(f, clientId)).with(csrf()).header("Authorization", auth(f.admin()))
                .contentType("application/json").content(json(body)));
    }

    private static String json(Map<String, Object> body) {
        StringBuilder sb = new StringBuilder("{");
        body.forEach((k, v) -> {
            if (sb.length() > 1) {
                sb.append(',');
            }
            sb.append('"').append(k).append("\":");
            sb.append(v == null ? "null" : v instanceof String s ? "\"" + s.replace("\"", "\\\"") + "\"" : v.toString());
        });
        return sb.append('}').toString();
    }

    // ================================================================================ CRUD + masking

    @Test
    void crud_normalisesAddresses_masksTheWebhook_andKeepsItEncryptedAtRest() throws Exception {
        Fixture f = newFixture("crud");
        Client brand = insertClient(f.profile().getId(), "Northstar", null);

        String created = postContact(f, brand.getId(), Map.of(
                "name", "  Anna Nguyen ", "email", "Anna@Client.Example", "phone", "+84 90 123 4567",
                "slackWebhookUrl", WEBHOOK, "emailEnabled", true, "whatsappEnabled", true, "slackEnabled", true,
                "note", "Marketing lead"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Anna Nguyen"))
                .andExpect(jsonPath("$.data.email").value("anna@client.example"))
                .andExpect(jsonPath("$.data.phoneE164").value("+84901234567"))
                .andExpect(jsonPath("$.data.slackWebhookConfigured").value(true))
                .andExpect(jsonPath("$.data.slackWebhookLast4").value("WXYZ"))
                .andExpect(jsonPath("$.data.slackWebhookUrl").doesNotExist())
                .andExpect(jsonPath("$.data.emailEnabled").value(true))
                .andExpect(jsonPath("$.data.whatsappEnabled").value(true))
                .andExpect(jsonPath("$.data.slackEnabled").value(true))
                .andExpect(jsonPath("$.data.clientId").value(brand.getId()))
                .andReturn().getResponse().getContentAsString();
        assertFalse(created.contains("hooks.slack.com"), "the webhook never leaves the server: " + created);
        String id = JsonPath.read(created, "$.data.id");

        ClientContact stored = contactRepository.findById(id).orElseThrow();
        assertNotNull(stored.getSlackWebhookEncrypted());
        assertFalse(stored.getSlackWebhookEncrypted().contains("hooks.slack.com"), "encrypted at rest");
        assertNotNull(stored.getEmailUnsubscribeToken());

        // PUT with slackWebhookUrl null keeps the stored webhook (the client never had it to send back).
        mockMvc.perform(put(base(f, brand.getId()) + "/" + id).with(csrf()).header("Authorization", auth(f.admin()))
                        .contentType("application/json").content(json(new java.util.LinkedHashMap<>(Map.of(
                                "name", "Anna N.", "email", "anna@client.example", "slackEnabled", true)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Anna N."))
                .andExpect(jsonPath("$.data.phoneE164").doesNotExist())
                .andExpect(jsonPath("$.data.slackWebhookConfigured").value(true))
                .andExpect(jsonPath("$.data.emailEnabled").value(false));

        // "" removes it — and Slack must be off then.
        mockMvc.perform(put(base(f, brand.getId()) + "/" + id).with(csrf()).header("Authorization", auth(f.admin()))
                        .contentType("application/json").content(json(Map.of(
                                "name", "Anna N.", "slackWebhookUrl", "", "slackEnabled", true))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1584));
        mockMvc.perform(put(base(f, brand.getId()) + "/" + id).with(csrf()).header("Authorization", auth(f.admin()))
                        .contentType("application/json").content(json(Map.of("name", "Anna N.", "slackWebhookUrl", ""))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.slackWebhookConfigured").value(false))
                .andExpect(jsonPath("$.data.slackWebhookLast4").doesNotExist());

        mockMvc.perform(get(base(f, brand.getId())).header("Authorization", auth(f.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        mockMvc.perform(delete(base(f, brand.getId()) + "/" + id).with(csrf()).header("Authorization", auth(f.admin())))
                .andExpect(status().isOk());
        mockMvc.perform(get(base(f, brand.getId())).header("Authorization", auth(f.admin())))
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get(base(f, brand.getId()) + "?includeArchived=true").header("Authorization", auth(f.admin())))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].archivedAt").exists());
        mockMvc.perform(put(base(f, brand.getId()) + "/" + id).with(csrf()).header("Authorization", auth(f.admin()))
                        .contentType("application/json").content(json(Map.of("name", "Back again"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1586));
    }

    // ================================================================================ validation

    @Test
    void validation_e164_email_slackSsrf_toggleNeedsAddress_projectInsideTheBrand() throws Exception {
        Fixture f = newFixture("valid");
        Client brand = insertClient(f.profile().getId(), "Northstar", null);
        Client otherBrand = insertClient(f.profile().getId(), "Lumen", null);
        Client otherProject = insertClient(f.profile().getId(), "Lumen launch", otherBrand.getId());

        postContact(f, brand.getId(), Map.of("name", "A", "email", "not-an-email"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1581));
        for (String phone : List.of("0901234567", "+0901234567", "+84 90 12x 4567", "+1234567890123456")) {
            postContact(f, brand.getId(), Map.of("name", "A", "phone", phone))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1582));
        }
        for (String hook : List.of("http://hooks.slack.com/services/T/B/X", "https://hooks.slack.com.evil.example/services/T/B/X",
                "https://evil.example/services/T/B/X", "https://hooks.slack.com/api/chat.postMessage",
                "https://hooks.slack.com:444/services/T/B/X", "https://hooks.slack.com/services/T/B/X?redirect=1")) {
            postContact(f, brand.getId(), Map.of("name", "A", "slackWebhookUrl", hook))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1583));
        }
        postContact(f, brand.getId(), Map.of("name", "A", "emailEnabled", true))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1584));
        postContact(f, brand.getId(), Map.of("name", "A", "email", "a@b.example", "whatsappEnabled", true))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1584));
        postContact(f, brand.getId(), Map.of("name", "A", "phone", "+84901234567", "slackEnabled", true))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1584));
        postContact(f, brand.getId(), Map.of("name", "A", "projectId", otherProject.getId()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1585));
        postContact(f, brand.getId(), Map.of("name", "  "))
                .andExpect(status().isBadRequest());
        assertTrue(contactRepository.findByProfileIdAndClientIdOrderByNameAscIdAsc(f.profile().getId(), brand.getId()).isEmpty());
    }

    // ================================================================================ project scope

    @Test
    void projectScope_projectPathListsBrandWidePlusItsOwn() throws Exception {
        Fixture f = newFixture("scope");
        Client brand = insertClient(f.profile().getId(), "Northstar", null);
        Client spring = insertClient(f.profile().getId(), "Spring", brand.getId());
        Client autumn = insertClient(f.profile().getId(), "Autumn", brand.getId());
        postContact(f, brand.getId(), Map.of("name", "Brand-wide")).andExpect(status().isOk());
        postContact(f, brand.getId(), Map.of("name", "Spring only", "projectId", spring.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.projectId").value(spring.getId()));
        // Created from a project's page, still a contact of the brand.
        postContact(f, autumn.getId(), Map.of("name", "Autumn only", "projectId", autumn.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.clientId").value(brand.getId()));

        assertNames(get(base(f, brand.getId())), f, List.of("Autumn only", "Brand-wide", "Spring only"));
        assertNames(get(base(f, spring.getId())), f, List.of("Brand-wide", "Spring only"));
        assertNames(get(base(f, brand.getId()) + "?projectId=" + autumn.getId()), f, List.of("Autumn only", "Brand-wide"));
    }

    private void assertNames(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, Fixture f,
                             List<String> expected) throws Exception {
        String body = mockMvc.perform(request.header("Authorization", auth(f.admin())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> names = JsonPath.read(body, "$.data[*].name");
        assertEquals(expected, names);
    }

    // ================================================================================ PII access

    @Test
    void pii_editor403_clientUser403_anotherProfile404() throws Exception {
        Fixture f = newFixture("pii");
        Client brand = insertClient(f.profile().getId(), "Northstar", null);
        String id = JsonPath.read(postContact(f, brand.getId(), Map.of("name", "Anna", "email", "anna@client.example"))
                .andReturn().getResponse().getContentAsString(), "$.data.id");

        User editor = member(f.workspace(), WorkspaceRole.MEMBER, UserRole.USER);
        mockMvc.perform(get(base(f, brand.getId())).header("Authorization", auth(editor)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(base(f, brand.getId())).with(csrf()).header("Authorization", auth(editor))
                        .contentType("application/json").content(json(Map.of("name", "X"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(base(f, brand.getId()) + "/" + id).with(csrf()).header("Authorization", auth(editor)))
                .andExpect(status().isForbidden());

        // A CLIENT account never reads contact PII. Velox refuses CLIENT-role accounts at every door (AccountRoleLock, OC B6:
        // treated as locked -> 401 at the JWT filter), which is stronger than the 403 an editor gets — even on an admin seat.
        User clientMember = member(f.workspace(), WorkspaceRole.MEMBER, UserRole.CLIENT);
        mockMvc.perform(get(base(f, brand.getId())).header("Authorization", auth(clientMember)))
                .andExpect(status().isUnauthorized());
        User clientOnAdminSeat = member(f.workspace(), WorkspaceRole.ADMIN, UserRole.CLIENT);
        mockMvc.perform(get(base(f, brand.getId())).header("Authorization", auth(clientOnAdminSeat)))
                .andExpect(status().isUnauthorized());
        // Real clients have no account: a review guest token is not a staff credential either.
        mockMvc.perform(get(base(f, brand.getId())).header("X-Guest-Token", "any-guest-token"))
                .andExpect(status().isUnauthorized());

        // Another agency: my brand id through their own workspace is simply not in their profile.
        Fixture other = newFixture("other");
        mockMvc.perform(get(base(other, brand.getId())).header("Authorization", auth(other.admin())))
                .andExpect(status().isNotFound());
        mockMvc.perform(put(base(other, brand.getId()) + "/" + id).with(csrf()).header("Authorization", auth(other.admin()))
                        .contentType("application/json").content(json(Map.of("name", "Stolen"))))
                .andExpect(status().isNotFound());
        // And my contact id under their own brand is a missing contact.
        Client theirBrand = insertClient(other.profile().getId(), "Theirs", null);
        mockMvc.perform(put(base(other, theirBrand.getId()) + "/" + id).with(csrf()).header("Authorization", auth(other.admin()))
                        .contentType("application/json").content(json(Map.of("name", "Stolen"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1580));
        assertEquals("Anna", contactRepository.findById(id).orElseThrow().getName());
    }

    // ================================================================================ email opt-out

    @Test
    void unsubscribe_previewMasks_postOptsOutOnce_newAddressStartsFresh() throws Exception {
        Fixture f = newFixture("unsub");
        Client brand = insertClient(f.profile().getId(), "Northstar", null);
        String id = JsonPath.read(postContact(f, brand.getId(), Map.of("name", "Anna", "email", "anna@client.example",
                "emailEnabled", true)).andReturn().getResponse().getContentAsString(), "$.data.id");
        String token = contactRepository.findById(id).orElseThrow().getEmailUnsubscribeToken();

        mockMvc.perform(get("/api/v1/client-contacts/unsubscribe").param("token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.maskedEmail").value("a*****a@client.example"))
                .andExpect(jsonPath("$.data.unsubscribed").value(false));
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/v1/client-contacts/unsubscribe").contentType("application/json")
                            .content("{\"token\":\"" + token + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.unsubscribed").value(true));
        }
        mockMvc.perform(post("/api/v1/client-contacts/unsubscribe").contentType("application/json")
                        .content("{\"token\":\"not-a-token\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1592));

        mockMvc.perform(get(base(f, brand.getId())).header("Authorization", auth(f.admin())))
                .andExpect(jsonPath("$.data[0].emailUnsubscribed").value(true))
                .andExpect(jsonPath("$.data[0].emailEnabled").value(true));
        // Editing other fields keeps the opt-out; a new address clears it.
        mockMvc.perform(put(base(f, brand.getId()) + "/" + id).with(csrf()).header("Authorization", auth(f.admin()))
                        .contentType("application/json").content(json(Map.of("name", "Anna B", "email", "anna@client.example",
                                "emailEnabled", true))))
                .andExpect(jsonPath("$.data.emailUnsubscribed").value(true));
        mockMvc.perform(put(base(f, brand.getId()) + "/" + id).with(csrf()).header("Authorization", auth(f.admin()))
                        .contentType("application/json").content(json(Map.of("name", "Anna B", "email", "anna.b@client.example",
                                "emailEnabled", true))))
                .andExpect(jsonPath("$.data.emailUnsubscribed").value(false));
        assertNull(contactRepository.findById(id).orElseThrow().getEmailUnsubscribedAt());
    }

    /**
     * W5 review fix (V74) — the opt-out belongs to the ADDRESS within the agency's profile, so the agency cannot undo it:
     * editing the address away and back restores it, archiving the contact and re-creating it with the address keeps it,
     * and a second contact with the address is opted out as well — and stays opted out when the first one is unsubscribed
     * later. Another profile's contact with the same address is that agency's business.
     */
    @Test
    void unsubscribe_isKeyedOnTheAddress_editingAwayAndBack_reCreating_orASecondContact_neverUndoesIt() throws Exception {
        Fixture f = newFixture("optout");
        Client brand = insertClient(f.profile().getId(), "Northstar", null);
        Client project = insertClient(f.profile().getId(), "Spring", brand.getId());
        String id = JsonPath.read(postContact(f, brand.getId(), Map.of("name", "Anna", "email", "anna@client.example",
                "emailEnabled", true)).andReturn().getResponse().getContentAsString(), "$.data.id");
        String twin = JsonPath.read(postContact(f, brand.getId(), Map.of("name", "Anna (Spring)",
                "email", "ANNA@client.example", "emailEnabled", true, "projectId", project.getId()))
                .andReturn().getResponse().getContentAsString(), "$.data.id");
        Fixture other = newFixture("optout-other");
        Client otherBrand = insertClient(other.profile().getId(), "Elsewhere", null);
        String elsewhere = JsonPath.read(postContact(other, otherBrand.getId(), Map.of("name", "Anna",
                "email", "anna@client.example", "emailEnabled", true)).andReturn().getResponse().getContentAsString(),
                "$.data.id");

        mockMvc.perform(post("/api/v1/client-contacts/unsubscribe").contentType("application/json")
                        .content("{\"token\":\"" + contactRepository.findById(id).orElseThrow().getEmailUnsubscribeToken()
                                + "\"}"))
                .andExpect(status().isOk());
        assertNotNull(contactRepository.findById(twin).orElseThrow().getEmailUnsubscribedAt(),
                "a second contact with the address in the profile is opted out too");
        assertNull(contactRepository.findById(elsewhere).orElseThrow().getEmailUnsubscribedAt(), "another agency");

        // Away and back: the opt-out comes back with the address.
        putContact(f, brand.getId(), id, "anna.new@client.example").andExpect(jsonPath("$.data.emailUnsubscribed").value(false));
        putContact(f, brand.getId(), id, "Anna@Client.Example").andExpect(jsonPath("$.data.emailUnsubscribed").value(true));

        // Archived and re-created: still opted out.
        mockMvc.perform(delete(base(f, brand.getId()) + "/" + id).with(csrf()).header("Authorization", auth(f.admin())))
                .andExpect(status().isOk());
        postContact(f, brand.getId(), Map.of("name", "Anna again", "email", "anna@client.example", "emailEnabled", true))
                .andExpect(jsonPath("$.data.emailUnsubscribed").value(true));
    }

    /**
     * W5 review fix — an agency save of a contact loaded BEFORE a concurrent public unsubscribe committed writes only the
     * columns it changed (@DynamicUpdate), so the stale "not opted out" never lands on top of the opt-out.
     */
    @Test
    void aStaleContactSaveCannotWriteTheOptOutBack() throws Exception {
        Fixture f = newFixture("stale");
        Client brand = insertClient(f.profile().getId(), "Northstar", null);
        String id = JsonPath.read(postContact(f, brand.getId(), Map.of("name", "Anna", "email", "stale@client.example",
                "emailEnabled", true)).andReturn().getResponse().getContentAsString(), "$.data.id");
        String token = contactRepository.findById(id).orElseThrow().getEmailUnsubscribeToken();

        // The agency's edit: loaded in its transaction BEFORE the client's unsubscribe (another thread) commits, saved after.
        new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            ClientContact stale = contactRepository.findById(id).orElseThrow();
            assertNull(stale.getEmailUnsubscribedAt());
            try {
                java.util.concurrent.CompletableFuture.runAsync(() -> {
                    try {
                        mockMvc.perform(post("/api/v1/client-contacts/unsubscribe").contentType("application/json")
                                        .content("{\"token\":\"" + token + "\"}"))
                                .andExpect(status().isOk());
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }).get(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            stale.setName("Anna renamed");
            contactRepository.saveAndFlush(stale);
        });

        ClientContact now = contactRepository.findById(id).orElseThrow();
        assertEquals("Anna renamed", now.getName());
        assertNotNull(now.getEmailUnsubscribedAt(), "the opt-out survived the stale save");
    }

    private ResultActions putContact(Fixture f, Integer clientId, String contactId, String email) throws Exception {
        return mockMvc.perform(put(base(f, clientId) + "/" + contactId).with(csrf()).header("Authorization", auth(f.admin()))
                .contentType("application/json").content(json(Map.of("name", "Anna", "email", email,
                        "emailEnabled", true))));
    }
}
