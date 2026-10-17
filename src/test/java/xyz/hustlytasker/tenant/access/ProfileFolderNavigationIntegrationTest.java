package xyz.hustlytasker.tenant.access;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.service.ClientService;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.*;
import xyz.hustlytasker.tenant.repository.*;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** The new visible hierarchy never merges or grants access to the legacy monthly security contexts. */
class ProfileFolderNavigationIntegrationTest extends AbstractIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JwtUtil jwt;
    @Autowired UserRepository users;
    @Autowired ProfileRepository profiles;
    @Autowired ProfileAccessRepository profileAccess;
    @Autowired WorkspaceRepository workspaces;
    @Autowired WorkspaceMemberRepository members;
    @Autowired TaskRepository tasks;
    @Autowired ClientService clients;
    @Autowired JdbcTemplate jdbc;
    MemberAccessFixture f;

    @BeforeEach void setup() { f = new MemberAccessFixture(mvc, jwt, users, profiles, profileAccess, workspaces, members, jdbc); }

    private Workspace month(MemberAccessFixture.Team team, String name) {
        return workspaces.save(Workspace.builder().name(name).profileId(team.profile().getId()).status(WorkspaceStatus.ACTIVE).build());
    }
    private Task task(Workspace ws, User assignee, int client, int day) {
        return tasks.save(Task.builder().title("Folder task " + day).workspaceId(ws.getId()).profileId(ws.getProfileId())
                .assigneeId(assignee.getId()).clientId(client).status(TaskStatusCatalog.IN_PROGRESS)
                .deadline(LocalDateTime.of(2026, 10, day, 10, 0)).jobPriceUSD(new BigDecimal("999"))
                .value(new BigDecimal("200")).wageVND(new BigDecimal("200")).profitVND(new BigDecimal("400")).build());
    }
    private String tree(Workspace ws) { return "/api/v1/workspaces/" + ws.getId() + "/crm/clients"; }

    @Test void aggregateUsesEachFoldersRoleAndMoneyAndRechecksMembershipRevocation() throws Exception {
        var team = f.team(); var september = month(team, "September"); var hidden = month(team, "Hidden");
        f.join(september, team.owner(), WorkspaceRole.MEMBER);
        var colleague = f.user("colleague"); f.join(september, colleague, WorkspaceRole.OWNER);
        f.profileRole(team.profile(), colleague, ProfileRole.USER);
        int client = f.client(team.profile(), "Brand", null);
        Task august = task(team.workspace(), team.owner(), client, 1);
        Task ownSeptember = task(september, team.owner(), client, 2);
        task(september, colleague, client, 3); task(hidden, team.owner(), client, 4);
        var foreign = f.team(); task(foreign.workspace(), team.owner(), f.client(foreign.profile(), "Foreign", null), 5);
        String base = "/api/v1/profiles/" + team.profile().getId();
        String auth = f.bearer(team.owner());

        mvc.perform(get(base + "/folders").header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].id", containsInAnyOrder(team.ws(), september.getId())))
                .andExpect(jsonPath("$.data[*].myRole", containsInAnyOrder("OWNER", "MEMBER")));
        mvc.perform(get(base + "/tasks?sort=deadline,asc&size=1&page=0").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.content[0].id").value(august.getId()))
                .andExpect(jsonPath("$.data.content[0].workspaceId").value(team.ws()))
                .andExpect(jsonPath("$.data.content[0].jobPriceUSD").value(999));
        mvc.perform(get(base + "/tasks?sort=deadline,asc&size=1&page=1").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.content[0].id").value(ownSeptember.getId()))
                .andExpect(jsonPath("$.data.content[0].jobPriceUSD", nullValue()))
                .andExpect(jsonPath("$.data.content[0].wageVND").value(200));
        var septemberTeam = new MemberAccessFixture.Team(team.profile(), september, colleague);
        f.grant(septemberTeam, colleague, team.owner(), "VIEW_MONEY", MemberAccessFixture.mode("WORKSPACE"))
                .andExpect(status().isOk());
        mvc.perform(get(base + "/tasks?sort=deadline,asc&size=1&page=1").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].jobPriceUSD").value(999));
        f.reset(septemberTeam, colleague, team.owner(), "VIEW_MONEY").andExpect(status().isOk());
        mvc.perform(get(base + "/tasks?sort=deadline,asc&size=1&page=1").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].jobPriceUSD", nullValue()));
        jdbc.update("DELETE FROM \"WorkspaceMember\" WHERE \"workspaceId\" = ? AND \"userId\" = ?", september.getId(), team.owner().getId());
        mvc.perform(get(base + "/tasks").header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1));
        mvc.perform(get(base + "/folders").header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].id", contains(team.ws())));
        mvc.perform(get("/api/v1/profiles/" + foreign.profile().getId() + "/tasks").header("Authorization", auth))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/profiles/" + foreign.profile().getId() + "/folders").header("Authorization", auth))
                .andExpect(status().isForbidden());
        jdbc.update("DELETE FROM \"ProfileAccess\" WHERE \"profileId\" = ? AND \"userId\" = ?", team.profile().getId(), team.owner().getId());
        mvc.perform(get(base + "/tasks").header("Authorization", auth)).andExpect(status().isForbidden());
    }

    @Test void monthTreesRetainNewEmptyProjectsAndKeepAmbiguousImportedExtrasDiscoverable() throws Exception {
        var team = f.team(); var september = month(team, "September"); f.join(september, team.owner(), WorkspaceRole.OWNER);
        int brand = f.client(team.profile(), "Brand", null);
        int august = f.client(team.profile(), "August project", brand);
        int later = f.client(team.profile(), "September project", brand);
        int extra = f.client(team.profile(), "Imported extra", brand);
        task(team.workspace(), team.owner(), august, 1); task(september, team.owner(), later, 2);
        // These are legacy copies, not proof of membership. The old creation-workspace column is also ambiguous.
        jdbc.update("UPDATE \"Client\" SET \"workspaceId\" = ? WHERE id = ?", team.ws(), extra);
        jdbc.update("INSERT INTO \"ProjectWorkspaceBrief\" (\"clientId\", \"workspaceId\", \"profileId\", content, \"legacyClientId\") VALUES (?, ?, ?, 'Copied', ?)",
                extra, team.ws(), team.profile().getId(), extra);
        var created = clients.createClient(team.owner().getId(), team.ws(), CreateClientRequest.builder().name("New empty project").parentId(brand).build());
        String auth = f.bearer(team.owner());
        mvc.perform(get(tree(team.workspace())).header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(brand))
                .andExpect(jsonPath("$.data[0].subsidiaries[*].id", containsInAnyOrder(august, created.getId())));
        mvc.perform(get(tree(september)).header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].subsidiaries[*].id", contains(later)));
        mvc.perform(get(tree(team.workspace()) + "/available").header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].subsidiaries[*].id", hasItem(extra)));
        for (int i = 0; i < 2; i++) mvc.perform(post(tree(team.workspace()) + "/" + extra + "/include")
                .with(csrf()).header("Authorization", auth)).andExpect(status().isOk());
        mvc.perform(get(tree(team.workspace())).header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].subsidiaries[*].id", containsInAnyOrder(august, created.getId(), extra)));
        mvc.perform(get(tree(september)).header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].subsidiaries[*].id", contains(later)));
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM \"WorkspaceClientMembership\" WHERE \"workspaceId\" = ? AND \"clientId\" = ?",
                Integer.class, team.ws(), extra));
    }

    @Test void pickerAndExplicitAddRequireBothAdministrativeScopesAndRejectForeignClient() throws Exception {
        var team = f.team(); var foreign = f.team();
        var editor = f.member(team, WorkspaceRole.MEMBER); var supervisor = f.member(team, WorkspaceRole.ADMIN);
        int client = f.client(team.profile(), "Empty", null);
        int other = f.client(foreign.profile(), "Foreign", null);
        for (User caller : java.util.List.of(editor, supervisor, foreign.owner())) {
            mvc.perform(get(tree(team.workspace()) + "/available").header("Authorization", f.bearer(caller)))
                    .andExpect(status().isForbidden());
            mvc.perform(post(tree(team.workspace()) + "/" + client + "/include").with(csrf()).header("Authorization", f.bearer(caller)))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post(tree(team.workspace()) + "/" + other + "/include").with(csrf()).header("Authorization", f.bearer(team.owner())))
                .andExpect(status().isNotFound());
        mvc.perform(get(tree(team.workspace())).header("Authorization", f.bearer(editor))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data", empty()));
    }

    @Test void nullableDeadlineOrderingAndEmptyMembershipProduceCorrectGlobalPages() throws Exception {
        var team = f.team(); var september = month(team, "September"); f.join(september, team.owner(), WorkspaceRole.OWNER);
        int client = f.client(team.profile(), "Brand", null);
        Task earliest = task(team.workspace(), team.owner(), client, 1);
        Task latest = task(september, team.owner(), client, 3);
        Task undated = task(team.workspace(), team.owner(), client, 2);
        jdbc.update("UPDATE \"Task\" SET deadline = NULL WHERE id = ?", undated.getId());
        String base = "/api/v1/profiles/" + team.profile().getId();
        mvc.perform(get(base + "/tasks?sort=deadline,desc").header("Authorization", f.bearer(team.owner())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[*].id", contains(undated.getId(), latest.getId(), earliest.getId())));
        mvc.perform(get(base + "/tasks?sort=deadline,asc").header("Authorization", f.bearer(team.owner())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[*].id", contains(earliest.getId(), latest.getId(), undated.getId())));
        var unassigned = f.user("no_folder"); f.profileRole(team.profile(), unassigned, ProfileRole.USER);
        mvc.perform(get(base + "/tasks").header("Authorization", f.bearer(unassigned)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(base + "/folders").header("Authorization", f.bearer(unassigned)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data", empty()));
    }
}
