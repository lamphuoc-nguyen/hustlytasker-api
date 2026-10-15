package xyz.hustlytasker.finance;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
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
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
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
import java.util.UUID;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F14 Giai đoạn D — D6's open question, confirmed against real rows instead of a Mockito stub: does a
 * sub-client's own task (its {@code Task.clientId} pointing at the BRAND, not the root) actually surface
 * when an admin opens the invoice modal for the ROOT client? The checklist flagged this as needing
 * confirmation "against real family-member tasks before Giai đoạn C — if sub-client tasks never actually
 * populate {@code clientId} with a brand's own id... the family-gather step is dead code" (same shape as
 * F13's D11 inert-guard finding). This proves the family gather ({@code ClientRepository.findPortalScope}
 * + {@code TaskRepository.findUnbilledTasksByWorkspaceIdAndClientIdIn}) is live, not dead: a root-only
 * task, a sub-client-only task, and a merged-away sibling's task are all queried through the real
 * {@code GET /unbilled-tasks} endpoint, and only the first two must come back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class FinanceUnbilledTaskFamilyScopeIntegrationTest {
    // This suite exercises payroll/finance with an explicitly authorized Supervisor (D6).
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate accessFixtureJdbc;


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
    @Autowired private TaskRepository taskRepository;
    @Autowired private JdbcTemplate jdbc;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    @Test
    void getUnbilledTasks_forRootClient_includesSubBrandTaskButNotAMergedAwaySibling() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("F14FamilyProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("F14Family_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
        User admin = userRepository.save(User.builder().username("f14_family_admin_" + UUID.randomUUID())
                .email("f14family@example.com").role(UserRole.USER).sessionVersion(0).build());
        xyz.hustlytasker.support.TestAccess.withMoney(accessFixtureJdbc, workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build()));

        int rootId = 400_000 + Math.abs(UUID.randomUUID().hashCode() % 100_000);
        int subBrandId = rootId + 1;
        int otherRootId = rootId + 2; // an unrelated family, must never leak in
        int mergedAwayId = rootId + 3; // sibling that has been merged into another client, must NOT surface

        // Raw JDBC — Client has no Java write path for INSERT and doesn't map createdAt/updatedAt,
        // same precedent PortalInvoicePdfIntegrationTest established for seeding a Client row. Explicit
        // ids here (not RETURNING id) because parentId/mergedIntoId below must reference them by value.
        insertClient(rootId, "Root", null, profile.getId(), null);
        insertClient(subBrandId, "Sub-brand", rootId, profile.getId(), null);
        insertClient(otherRootId, "Unrelated root", null, profile.getId(), null);
        insertClient(mergedAwayId, "Merged sibling", rootId, profile.getId(), otherRootId);

        Task rootTask = taskRepository.save(Task.builder().title("Root's own task").workspaceId(ws.getId())
                .clientId(rootId).status(TaskStatusCatalog.COMPLETED).jobPriceUSD(BigDecimal.valueOf(50))
                .invoiceStatus(InvoiceTaskStatus.UNBILLED).isArchived(false).version(0).build());
        Task subBrandTask = taskRepository.save(Task.builder().title("Sub-brand's own task").workspaceId(ws.getId())
                .clientId(subBrandId).status(TaskStatusCatalog.COMPLETED).jobPriceUSD(BigDecimal.valueOf(75))
                .invoiceStatus(InvoiceTaskStatus.UNBILLED).isArchived(false).version(0).build());
        taskRepository.save(Task.builder().title("Unrelated root's task").workspaceId(ws.getId())
                .clientId(otherRootId).status(TaskStatusCatalog.COMPLETED).jobPriceUSD(BigDecimal.valueOf(999))
                .invoiceStatus(InvoiceTaskStatus.UNBILLED).isArchived(false).version(0).build());
        taskRepository.save(Task.builder().title("Merged-away sibling's task").workspaceId(ws.getId())
                .clientId(mergedAwayId).status(TaskStatusCatalog.COMPLETED).jobPriceUSD(BigDecimal.valueOf(999))
                .invoiceStatus(InvoiceTaskStatus.UNBILLED).isArchived(false).version(0).build());

        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/finance/unbilled-tasks")
                        .with(csrf()).header("Authorization", bearerFor(admin))
                        .param("clientId", String.valueOf(rootId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[*].id").value(containsInAnyOrder(rootTask.getId(), subBrandTask.getId())));
    }

    private void insertClient(int id, String name, Integer parentId, String profileId, Integer mergedIntoId) {
        jdbc.update("INSERT INTO \"Client\" (id, name, \"parentId\", \"profileId\", status, \"mergedIntoId\", "
                        + "\"updatedAt\") VALUES (?, ?, ?, ?, 'ACTIVE', ?, now())",
                id, name, parentId, profileId, mergedIntoId);
    }
}
