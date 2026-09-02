package xyz.hustlytasker.crm;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.finance.entity.Invoice;
import xyz.hustlytasker.finance.repository.InvoiceRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * F15 Giai đoạn H — D3 backlog (checklist Giai đoạn F-H): real-Postgres coverage for
 * {@code deleteClient}/{@code restoreClient}/{@code permanentlyDeleteClient} that Mockito can't prove —
 * D8's recursive multi-level cascade against real FK rows, D9's single-row (not cascading) restore, D6's
 * active-children block, and D10's actual {@code Invoice_clientId_fkey RESTRICT} translating to
 * {@code CRM_CLIENT_HAS_INVOICE} through a real {@code DataIntegrityViolationException}, not a mocked one.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class CrmClientLifecycleIntegrationTest {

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

    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private InvoiceRepository invoiceRepository;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private record Fixture(Workspace workspace, Profile profile, User admin) {}

    private Fixture newFixture(String tag) {
        Profile profile = profileRepository.save(
                Profile.builder().name("F15Lifecycle_" + tag + "_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("F15Lifecycle_" + tag + "_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder()
                .username("f15_lifecycle_" + tag + "_" + UUID.randomUUID())
                .email(tag.toLowerCase() + UUID.randomUUID() + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        return new Fixture(ws, profile, admin);
    }

    private Client insertClient(String profileId, String name, Integer parentId) {
        return clientRepository.save(Client.builder()
                .name(name).profileId(profileId).parentId(parentId).status("ACTIVE")
                .tier(ClientTier.standard).inputQuality(3).paymentRating(3)
                .depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
    }

    // D8 (cascade) + D9 (single-row restore, NOT cascading) + D11 (getTrashedClients) end to end.
    @Test
    void deleteClient_cascadesFullSubtree_thenRestoreIsSingleRowOnly() throws Exception {
        Fixture f = newFixture("cascade");
        Client root = insertClient(f.profile().getId(), "Root", null);
        Client child = insertClient(f.profile().getId(), "Child", root.getId());
        Client grandchild = insertClient(f.profile().getId(), "Grandchild", child.getId());

        mockMvc.perform(delete("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/" + root.getId())
                        .with(csrf()).header("Authorization", bearerFor(f.admin())))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());

        // Every row in the subtree — not just the direct child — is SOFT_DELETED.
        assertEquals("SOFT_DELETED", clientRepository.findById(root.getId()).orElseThrow().getStatus());
        assertEquals("SOFT_DELETED", clientRepository.findById(child.getId()).orElseThrow().getStatus());
        assertEquals("SOFT_DELETED", clientRepository.findById(grandchild.getId()).orElseThrow().getStatus());

        // D11 — flat trash listing surfaces all three.
        String trashJson = mockMvc.perform(get("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/trash")
                        .header("Authorization", bearerFor(f.admin())))
                .andReturn().getResponse().getContentAsString();
        assertTrue(trashJson.contains("Root") && trashJson.contains("Child") && trashJson.contains("Grandchild"));

        // D9 — restoring the root does NOT cascade back down; child/grandchild stay in the trash.
        mockMvc.perform(post("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/" + root.getId() + "/restore")
                        .with(csrf()).header("Authorization", bearerFor(f.admin())))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());

        Client restoredRoot = clientRepository.findById(root.getId()).orElseThrow();
        assertEquals("ACTIVE", restoredRoot.getStatus());
        assertNull(restoredRoot.getDeletedAt());
        assertEquals("SOFT_DELETED", clientRepository.findById(child.getId()).orElseThrow().getStatus(),
                "restoreClient must not cascade to descendants (D9)");
    }

    // D6 — permanentlyDeleteClient blocks while a non-MERGED child still exists, then succeeds once it's gone.
    @Test
    void permanentlyDeleteClient_blocksOnActiveChildren_thenSucceedsOnceChildRemoved() throws Exception {
        Fixture f = newFixture("children");
        Client root = insertClient(f.profile().getId(), "Root", null);
        Client child = insertClient(f.profile().getId(), "Child", root.getId());
        root.setStatus("SOFT_DELETED");
        root.setDeletedAt(LocalDateTime.now());
        clientRepository.save(root);

        mockMvc.perform(delete("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/" + root.getId() + "/permanent")
                        .with(csrf()).header("Authorization", bearerFor(f.admin())))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        assertTrue(clientRepository.findById(root.getId()).isPresent(), "blocked delete must not remove the row");

        // Remove the blocking child (hard-delete it directly — it has no children/invoices of its own).
        clientRepository.deleteById(child.getId());

        mockMvc.perform(delete("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients/" + root.getId() + "/permanent")
                        .with(csrf()).header("Authorization", bearerFor(f.admin())))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertTrue(clientRepository.findById(root.getId()).isEmpty(), "root must be gone once the guard clears");
    }

    // D10 — the real Invoice_clientId_fkey RESTRICT fires and is translated to CRM_CLIENT_HAS_INVOICE, not a
    // raw 500 constraint-violation leak.
    @Test
    void permanentlyDeleteClient_blocksOnRealInvoiceForeignKey() throws Exception {
        Fixture f = newFixture("invoice");
        Client target = insertClient(f.profile().getId(), "Billed Client", null);
        target.setStatus("SOFT_DELETED");
        target.setDeletedAt(LocalDateTime.now());
        clientRepository.save(target);

        invoiceRepository.save(Invoice.builder()
                .invoiceNumber("INV-" + UUID.randomUUID())
                .clientId(target.getId())
                .createdBy(f.admin().getId())
                .issueDate(LocalDateTime.now())
                .subtotalAmount(BigDecimal.TEN)
                .depositDeducted(BigDecimal.ZERO)
                .taxPercent(BigDecimal.ZERO)
                .taxAmount(BigDecimal.ZERO)
                .totalDue(BigDecimal.TEN)
                .billingSnapshot("{}")
                .build());

        String body = mockMvc.perform(delete("/api/v1/workspaces/" + f.workspace().getId()
                        + "/crm/clients/" + target.getId() + "/permanent")
                        .with(csrf()).header("Authorization", bearerFor(f.admin())))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest())
                .andReturn().getResponse().getContentAsString();

        assertTrue(body.contains("hoá đơn"), "must surface the friendly CRM_CLIENT_HAS_INVOICE message");
        assertTrue(clientRepository.findById(target.getId()).isPresent(), "the RESTRICT fk must have blocked the delete");
    }
}
