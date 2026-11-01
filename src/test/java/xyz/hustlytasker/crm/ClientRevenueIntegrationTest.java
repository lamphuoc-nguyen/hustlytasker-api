package xyz.hustlytasker.crm;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.crm.repository.WorkspaceClientMembershipRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.*;
import xyz.hustlytasker.tenant.repository.*;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Folder-scoped aggregates and the actual HTTP money boundary, against isolated Testcontainers Postgres. */
class ClientRevenueIntegrationTest extends AbstractIntegrationTest {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JwtUtil jwt;
    @Autowired private UserRepository users;
    @Autowired private ProfileRepository profiles;
    @Autowired private ProfileAccessRepository profileAccess;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private WorkspaceMemberRepository members;
    @Autowired private ClientRepository clients;
    @Autowired private TaskRepository tasks;
    @Autowired private WorkspaceClientMembershipRepository membership;
    @Autowired private EntityManagerFactory entityManagerFactory;

    private Profile profile;
    private Workspace folder;
    private User owner;
    private User editor;

    @BeforeEach
    void setUp() {
        profile = profiles.save(Profile.builder().name("Revenue " + UUID.randomUUID()).build());
        folder = folder();
        owner = member(WorkspaceRole.OWNER, ProfileRole.OWNER);
        editor = member(WorkspaceRole.MEMBER, ProfileRole.USER);
    }

    @Test
    void sumsJobPricesForCompletedAndEveryOtherNonCancelledStatus() throws Exception {
        Client brand = brand(null);
        task(brand, TaskStatusCatalog.COMPLETED, "1200.25");
        task(brand, TaskStatusCatalog.COMPLETED, "49.75");
        int openCount = 0;
        for (String taskStatus : TaskStatusCatalog.VALID) {
            if (TaskStatusCatalog.TERMINAL.contains(taskStatus)) continue;
            task(brand, taskStatus, "10.50");
            openCount++;
        }
        JsonNode response = row(read(owner), brand);
        money(response, "1250", new BigDecimal("10.50").multiply(BigDecimal.valueOf(openCount)).toPlainString());
    }

    @Test
    void excludesAnotherFolderEvenForTheSameBrandInTheSameAgency() throws Exception {
        Client brand = brand(null);
        task(brand, TaskStatusCatalog.COMPLETED, "25");
        task(brand, TaskStatusCatalog.IN_PROGRESS, "15");
        task(brand, folder(), TaskStatusCatalog.COMPLETED, "9000", false);
        task(brand, folder(), TaskStatusCatalog.IN_PROGRESS, "8000", false);
        money(row(read(owner), brand), "25", "15");
    }

    @Test
    void excludesArchivedCancelledUnpricedAndUnassignedBrandTasks() throws Exception {
        Client brand = brand(null);
        task(brand, TaskStatusCatalog.COMPLETED, "25");
        task(brand, TaskStatusCatalog.REVISION, "15");
        task(brand, folder, TaskStatusCatalog.COMPLETED, "9000", true);
        task(brand, folder, TaskStatusCatalog.IN_PROGRESS, "8000", true);
        task(brand, TaskStatusCatalog.CANCELLED, "7000");
        task(brand, TaskStatusCatalog.COMPLETED, null);
        task(brand, TaskStatusCatalog.IN_PROGRESS, null);
        task(null, TaskStatusCatalog.COMPLETED, "6000");
        money(row(read(owner), brand), "25", "15");

        Client unpriced = brand(null);
        task(unpriced, TaskStatusCatalog.COMPLETED, null);
        assertTrue(tasks.aggregateClientRevenueByWorkspaceId(folder.getId(), TaskStatusCatalog.COMPLETED,
                        TaskStatusCatalog.CANCELLED_ANY).stream().noneMatch(r -> unpriced.getId().equals(r.getClientId())),
                "A null price is excluded from aggregation, not treated as a priced zero-dollar task");
        money(row(read(owner), unpriced), "0", "0");
    }

    @Test
    void parentIncludesItsChildrenWhileEachChildKeepsOnlyItsOwnRevenue() throws Exception {
        Client parent = brand(null), first = brand(parent), second = brand(parent);
        task(parent, TaskStatusCatalog.COMPLETED, "100");
        task(parent, TaskStatusCatalog.IN_PROGRESS, "10");
        task(first, TaskStatusCatalog.COMPLETED, "200");
        task(first, TaskStatusCatalog.IN_PROGRESS, "20");
        task(second, TaskStatusCatalog.COMPLETED, "300");
        task(second, TaskStatusCatalog.IN_PROGRESS, "30");
        JsonNode response = row(read(owner), parent);
        money(response, "600", "60");
        money(row(response.path("subsidiaries"), first), "200", "20");
        money(row(response.path("subsidiaries"), second), "300", "30");
    }

    @Test
    void trashedProjectIsExcludedFromTheAggregateAndItsParent() throws Exception {
        Client parent = brand(null), trashed = brand(parent);
        task(parent, TaskStatusCatalog.COMPLETED, "100");
        task(trashed, TaskStatusCatalog.COMPLETED, "9000");
        task(trashed, TaskStatusCatalog.IN_PROGRESS, "8000");
        trashed.setStatus("SOFT_DELETED");
        clients.save(trashed);
        money(row(read(owner), parent), "100", "0");
        assertTrue(tasks.aggregateClientRevenueByWorkspaceId(folder.getId(), TaskStatusCatalog.COMPLETED,
                        TaskStatusCatalog.CANCELLED_ANY).stream().noneMatch(r -> trashed.getId().equals(r.getClientId())));
    }

    @Test
    void editorGetsNullMoneyInRawJsonAndDoesNotExecuteTheAggregate() throws Exception {
        Client parent = brand(null), child = brand(parent);
        task(parent, TaskStatusCatalog.COMPLETED, "1357");
        task(child, TaskStatusCatalog.IN_PROGRESS, "2468");
        Statistics statistics = statistics();
        boolean enabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            JsonNode response = row(read(editor), parent);
            noMoney(response);
            noMoney(row(response.path("subsidiaries"), child));
            assertEquals(0, aggregateQueries(statistics));
            assertFalse(response.toString().contains("1357"));
            assertFalse(response.toString().contains("2468"));
        } finally {
            statistics.setStatisticsEnabled(enabled);
        }
    }

    @Test
    void projectMoneyGrantDoesNotRevealTheParentOrOtherBrandsAndRevocationTakesEffect() throws Exception {
        Client parent = brand(null), allowed = brand(parent), hidden = brand(parent), other = brand(null);
        task(parent, TaskStatusCatalog.COMPLETED, "100");
        task(allowed, TaskStatusCatalog.COMPLETED, "200");
        task(allowed, TaskStatusCatalog.IN_PROGRESS, "20");
        task(hidden, TaskStatusCatalog.COMPLETED, "300");
        task(other, TaskStatusCatalog.COMPLETED, "400");
        grant("{\"mode\":\"PROJECTS\",\"clientIds\":[" + allowed.getId() + "]}");
        JsonNode response = read(editor);
        noMoney(row(response, parent));
        money(row(row(response, parent).path("subsidiaries"), allowed), "200", "20");
        noMoney(row(row(response, parent).path("subsidiaries"), hidden));
        noMoney(row(response, other));
        grant("{\"mode\":\"OFF\"}");
        noMoney(row(row(read(editor), parent).path("subsidiaries"), allowed));
    }

    @Test
    void availableAndSingleClientResponsesLeaveRevenueNull() throws Exception {
        Client parent = brand(null), child = brand(parent);
        task(parent, TaskStatusCatalog.COMPLETED, "100");
        task(child, TaskStatusCatalog.COMPLETED, "200");
        JsonNode available = json.readTree(mvc.perform(get(url() + "/available").header("Authorization", bearer(owner)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        noRevenue(row(available, parent));
        noRevenue(row(row(available, parent).path("subsidiaries"), child));
        JsonNode included = json.readTree(mvc.perform(post(url() + "/" + parent.getId() + "/include")
                        .with(csrf()).header("Authorization", bearer(owner)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        noRevenue(included);
    }

    @Test
    void manyBrandsStillUseOneAggregateAndAConstantQueryCountWithoutLoadingTasks() throws Exception {
        task(brand(null), TaskStatusCatalog.COMPLETED, "100");
        read(owner); // Warm request infrastructure before measuring the list.
        Statistics statistics = statistics();
        boolean enabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            assertEquals(1, read(owner).size());
            long singleBrandStatements = statistics.getPrepareStatementCount();
            assertEquals(1, aggregateQueries(statistics));
            assertEquals(0, statistics.getEntityStatistics(Task.class.getName()).getLoadCount());
            for (int i = 0; i < 20; i++) {
                Client parent = brand(null);
                task(parent, TaskStatusCatalog.COMPLETED, "100");
                task(brand(parent), TaskStatusCatalog.IN_PROGRESS, "20");
            }
            statistics.clear();
            assertEquals(21, read(owner).size());
            assertEquals(1, aggregateQueries(statistics));
            assertEquals(singleBrandStatements, statistics.getPrepareStatementCount());
            assertEquals(0, statistics.getEntityStatistics(Task.class.getName()).getLoadCount());
        } finally {
            statistics.setStatisticsEnabled(enabled);
        }
    }

    private Workspace folder() {
        return workspaces.save(Workspace.builder().name("Revenue folder " + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
    }

    private User member(WorkspaceRole workspaceRole, ProfileRole profileRole) {
        String name = "revenue_" + UUID.randomUUID();
        User user = users.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        members.save(WorkspaceMember.builder().workspaceId(folder.getId()).userId(user.getId()).role(workspaceRole).build());
        profileAccess.save(ProfileAccess.builder().profileId(profile.getId()).userId(user.getId()).role(profileRole).build());
        return user;
    }

    private Client brand(Client parent) {
        Client brand = clients.save(Client.builder().profileId(profile.getId()).name("Brand " + UUID.randomUUID())
                .parentId(parent == null ? null : parent.getId()).status("ACTIVE").depositBalance(BigDecimal.TEN)
                .updatedAt(LocalDateTime.now()).build());
        membership.include(folder.getId(), brand.getId(), profile.getId(), owner.getId(), "EXPLICIT_ADD");
        return brand;
    }

    private void task(Client client, String status, String price) {
        task(client, folder, status, price, false);
    }

    private void task(Client client, Workspace workspace, String status, String price, boolean archived) {
        tasks.save(Task.builder().title("Revenue task").workspaceId(workspace.getId()).profileId(profile.getId())
                .clientId(client == null ? null : client.getId()).assigneeId(editor.getId()).status(status).isArchived(archived)
                .value(new BigDecimal("999999")).wageVND(new BigDecimal("888888"))
                .jobPriceUSD(price == null ? null : new BigDecimal(price)).build());
    }

    private String url() { return "/api/v1/workspaces/" + folder.getId() + "/crm/clients"; }

    private String bearer(User user) {
        return "Bearer " + jwt.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private JsonNode read(User caller) throws Exception {
        return json.readTree(mvc.perform(get(url()).header("Authorization", bearer(caller)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
    }

    private void grant(String body) throws Exception {
        mvc.perform(put("/api/v1/workspaces/" + folder.getId() + "/members/" + editor.getId() + "/access/VIEW_MONEY")
                        .with(csrf()).header("Authorization", bearer(owner)).contentType("application/json").content(body))
                .andExpect(status().isOk());
    }

    private static JsonNode row(JsonNode rows, Client client) {
        for (JsonNode row : rows) if (row.path("id").asInt() == client.getId()) return row;
        throw new AssertionError("Missing brand " + client.getId() + " in " + rows);
    }

    private static void money(JsonNode row, String completed, String open) {
        assertTrue(row.path("revenueUSD").isNumber(), row.toString());
        assertTrue(row.path("openRevenueUSD").isNumber(), row.toString());
        assertEquals(0, new BigDecimal(completed).compareTo(row.path("revenueUSD").decimalValue()));
        assertEquals(0, new BigDecimal(open).compareTo(row.path("openRevenueUSD").decimalValue()));
    }

    private static void noRevenue(JsonNode row) {
        assertTrue(row.path("revenueUSD").isNull(), row.toString());
        assertTrue(row.path("openRevenueUSD").isNull(), row.toString());
    }

    private static void noMoney(JsonNode row) {
        noRevenue(row);
        assertTrue(row.path("depositBalance").isNull(), row.toString());
    }

    private Statistics statistics() { return entityManagerFactory.unwrap(SessionFactory.class).getStatistics(); }

    private static long aggregateQueries(Statistics statistics) {
        return Arrays.stream(statistics.getQueries()).filter(query -> query.contains("AS openRevenueUSD"))
                .mapToLong(query -> statistics.getQueryStatistics(query).getExecutionCount()).sum();
    }
}
