package xyz.hustlytasker.tenant.access;

import org.junit.jupiter.api.BeforeEach;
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
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P01 (master plan F1, SPEC.md §6 R0): every role gets the D6 default table on a fresh account — Owner full, a new Supervisor
 * own tasks until managed projects are set (a missing scope never means all projects), then exactly those projects with
 * their sub-clients, Editor own tasks in all three views, money and edits off for both, and a Client (never a workspace
 * member) gets nothing.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class MemberAccessDefaultsIntegrationTest {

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
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ProfileAccessRepository profileAccessRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private JdbcTemplate jdbc;

    private MemberAccessFixture f;

    @BeforeEach
    void setUp() {
        f = new MemberAccessFixture(mockMvc, jwtUtil, userRepository, profileRepository, profileAccessRepository,
                workspaceRepository, workspaceMemberRepository, jdbc);
    }

    @Test
    void theOwnerSeesEverythingAcrossTheWorkspace() throws Exception {
        MemberAccessFixture.Team team = f.team();

        f.me(team, team.owner()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("OWNER"))
                .andExpect(jsonPath("$.data.businessRole").value("OWNER"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("WORKSPACE"))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.mode").value("WORKSPACE"))
                .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.mode").value("WORKSPACE"))
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.mode").value("WORKSPACE"))
                .andExpect(jsonPath("$.data.permissions.EDIT_BRIEF.mode").value("WORKSPACE"))
                .andExpect(jsonPath("$.data.permissions.EDIT_LINKS.mode").value("WORKSPACE"))
                .andExpect(jsonPath("$.data.permissions.EDIT_CONTACTS.mode").value("WORKSPACE"))
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.source").value("ROLE_DEFAULT"));
    }

    @Test
    void aNewSupervisorSeesOnlyOwnTasksUntilManagedProjectsAreSetThenExactlyThose() throws Exception {
        MemberAccessFixture.Team team = f.team();
        User supervisor = f.member(team, WorkspaceRole.ADMIN);
        int brand = f.client(team.profile(), "DentalSale", null);
        int project = f.client(team.profile(), "DentalSale video", brand);
        f.client(team.profile(), "Mayland", null); // an unrelated brand: never part of the managed scope

        f.me(team, supervisor).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.businessRole").value("SUPERVISOR"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.source").value("ROLE_DEFAULT"))
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_BRIEF.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_LINKS.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_CONTACTS.mode").value("OFF"))
                .andExpect(jsonPath("$.data.managedProjectIds", empty()))
                .andExpect(jsonPath("$.data.delegation", nullValue()));

        f.managed(team, team.owner(), supervisor, MemberAccessFixture.ids(brand)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.managedProjectIds", containsInAnyOrder(brand)));

        f.me(team, supervisor).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("PROJECTS"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.clientIds", containsInAnyOrder(brand, project)))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.clientIds", containsInAnyOrder(brand, project)))
                .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.clientIds", containsInAnyOrder(brand, project)))
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_BRIEF.mode").value("OFF"))
                .andExpect(jsonPath("$.data.managedProjectIds", containsInAnyOrder(brand)));

        // Clearing the list goes back to own tasks — never to every project.
        f.managed(team, team.owner(), supervisor, "{\"clientIds\":[]}").andExpect(status().isOk());
        f.me(team, supervisor).andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("OWN"));
        f.me(team, supervisor).andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.clientIds", empty()));
    }

    @Test
    void anEditorHasTheThreePersonalViewsAndNoMoneyOrEdits() throws Exception {
        MemberAccessFixture.Team team = f.team();
        User editor = f.member(team, WorkspaceRole.MEMBER);

        f.me(team, editor).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("MEMBER"))
                .andExpect(jsonPath("$.data.businessRole").value("EDITOR"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_BRIEF.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_LINKS.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_CONTACTS.mode").value("OFF"));
    }

    @Test
    void aClientOrAStrangerIsNotAMemberAndGetsTheGenericRefusal() throws Exception {
        MemberAccessFixture.Team team = f.team();
        User client = f.user("client");
        f.profileRole(team.profile(), client, ProfileRole.CLIENT);
        User stranger = f.user("stranger");

        f.me(team, client).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));
        f.me(team, stranger).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));
        f.list(team, client).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));
    }

    @Test
    void managedProjectsAreTheOwnersToSetOnSupervisorsOnlyAndWithinTheProfile() throws Exception {
        MemberAccessFixture.Team team = f.team();
        MemberAccessFixture.Team otherTeam = f.team();
        User supervisor = f.member(team, WorkspaceRole.ADMIN);
        User otherSupervisor = f.member(team, WorkspaceRole.ADMIN);
        User editor = f.member(team, WorkspaceRole.MEMBER);
        int mine = f.client(team.profile(), "Mine", null);
        int foreign = f.client(otherTeam.profile(), "Foreign", null);

        // Only the Owner: a Supervisor gets the generic refusal.
        f.managed(team, otherSupervisor, supervisor, MemberAccessFixture.ids(mine))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));
        // A project of another profile.
        f.managed(team, team.owner(), supervisor, MemberAccessFixture.ids(foreign))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1611));
        // Not a Supervisor, the Owner themself, a stranger.
        f.managed(team, team.owner(), editor, MemberAccessFixture.ids(mine))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1612));
        f.managed(team, team.owner(), team.owner(), MemberAccessFixture.ids(mine))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1612));
        f.managed(team, team.owner(), otherTeam.owner(), MemberAccessFixture.ids(mine))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1612));

        f.managed(team, team.owner(), supervisor, MemberAccessFixture.ids(mine)).andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM \"MemberAccessChange\" WHERE \"workspaceId\" = ? AND \"targetUserId\" = ? AND kind = 'SCOPE_SET'",
                Integer.class, team.ws(), supervisor.getId()));
    }
}
