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
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P07 (master plan F1, SPEC.md §6 R0): a Supervisor without a delegation changes nobody's access; with one, only the
 * delegated keys, for the delegated editors, inside the ceiling AND inside their own current scope, never on themselves.
 * Narrowing the delegation or the Supervisor's own scope narrows what they granted on the next read; revoking it ends every
 * delegated row while the Owner's direct rows stay exactly as they were. Demoting the Supervisor revokes it too.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class MemberAccessDelegationIntegrationTest {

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
    private MemberAccessFixture.Team team;
    private User supervisor;
    private User otherSupervisor;
    private User minh;
    private User lan;
    private int brandA;
    private int projectA1;
    private int brandB;

    @BeforeEach
    void setUp() throws Exception {
        f = new MemberAccessFixture(mockMvc, jwtUtil, userRepository, profileRepository, profileAccessRepository,
                workspaceRepository, workspaceMemberRepository, jdbc);
        team = f.team();
        supervisor = f.member(team, WorkspaceRole.ADMIN);
        otherSupervisor = f.member(team, WorkspaceRole.ADMIN);
        minh = f.member(team, WorkspaceRole.MEMBER);
        lan = f.member(team, WorkspaceRole.MEMBER);
        brandA = f.client(team.profile(), "DentalSale", null);
        projectA1 = f.client(team.profile(), "DentalSale October", brandA);
        brandB = f.client(team.profile(), "Mayland", null);
        // The Supervisor manages brand A (and so its project A1).
        f.managed(team, team.owner(), supervisor, MemberAccessFixture.ids(brandA)).andExpect(status().isOk());
    }

    private String delegation(String maxMode, String clientIds, String editors) {
        return "{\"allowedPermissions\":[\"VIEW_WORKLOAD\",\"VIEW_ANALYTICS\"],\"maxMode\":\"" + maxMode + "\","
                + "\"clientIds\":[" + clientIds + "],\"allEditors\":false,\"editorUserIds\":[" + editors + "]}";
    }

    private String q(User user) {
        return "\"" + user.getId() + "\"";
    }

    @Test
    void withoutADelegationASupervisorChangesNobody() throws Exception {
        f.grant(team, supervisor, minh, "VIEW_WORKLOAD", MemberAccessFixture.projects(brandA))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1613));
        f.reset(team, supervisor, minh, "VIEW_WORKLOAD")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1613));
        f.list(team, supervisor).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1613));
        // Delegation itself is the Owner's: a Supervisor gets the generic refusal.
        f.delegate(team, otherSupervisor, supervisor, delegation("WORKSPACE", "", q(minh)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessGrant\" WHERE \"workspaceId\" = ?",
                Integer.class, team.ws()));
    }

    @Test
    void aDelegatedSupervisorGrantsOnlyTheAllowedKeysToTheAllowedEditorsWithinBothLimits() throws Exception {
        f.delegate(team, team.owner(), supervisor, delegation("PROJECTS", brandA + "," + brandB, q(minh)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.delegation.maxMode").value("PROJECTS"))
                .andExpect(jsonPath("$.data.delegation.allowedPermissions", containsInAnyOrder("VIEW_WORKLOAD", "VIEW_ANALYTICS")));
        f.me(team, supervisor).andExpect(jsonPath("$.data.delegation.editorUserIds", containsInAnyOrder(minh.getId())));

        // Allowed: key, editor, inside the ceiling and inside the Supervisor's own scope (A).
        f.grant(team, supervisor, minh, "VIEW_WORKLOAD", MemberAccessFixture.projects(brandA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.source").value("DELEGATED"))
                .andExpect(jsonPath("$.data.permissions", not(hasKey("VIEW_CALENDAR"))));
        f.me(team, minh).andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("PROJECTS"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.clientIds", containsInAnyOrder(brandA, projectA1)))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.source").value("DELEGATED"));

        // Refused: a key not delegated, an editor outside the group, beyond the ceiling, beyond their own scope (B is in the
        // ceiling but the Supervisor manages only A), a non-editor, themself.
        f.grant(team, supervisor, minh, "VIEW_CALENDAR", MemberAccessFixture.projects(brandA))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1613));
        f.grant(team, supervisor, minh, "VIEW_MONEY", MemberAccessFixture.projects(brandA))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1613));
        f.grant(team, supervisor, lan, "VIEW_WORKLOAD", MemberAccessFixture.projects(brandA))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1613));
        f.grant(team, supervisor, minh, "VIEW_WORKLOAD", MemberAccessFixture.mode("WORKSPACE"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1613));
        f.grant(team, supervisor, minh, "VIEW_ANALYTICS", MemberAccessFixture.projects(brandB))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1613));
        f.grant(team, supervisor, otherSupervisor, "VIEW_WORKLOAD", MemberAccessFixture.projects(brandA))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1613));
        f.grant(team, supervisor, supervisor, "VIEW_WORKLOAD", MemberAccessFixture.projects(brandA))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1612));
        f.grant(team, supervisor, team.owner(), "VIEW_WORKLOAD", MemberAccessFixture.projects(brandA))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1612));

        // The Supervisor's list: their editor group only, the delegated keys only, no managed/delegation details.
        f.list(team, supervisor).andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].userId").value(minh.getId()))
                .andExpect(jsonPath("$.data[0].permissions.VIEW_WORKLOAD.mode").value("PROJECTS"))
                .andExpect(jsonPath("$.data[0].permissions", not(hasKey("VIEW_MONEY"))))
                .andExpect(jsonPath("$.data[0].delegation").value(nullValue()));

        // The Supervisor removes their own row: back to the role default.
        f.reset(team, supervisor, minh, "VIEW_WORKLOAD").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.source").value("ROLE_DEFAULT"));
    }

    @Test
    void narrowingTheDelegationOrTheSupervisorsScopeNarrowsWhatTheyGrantedOnTheNextRead() throws Exception {
        f.delegate(team, team.owner(), supervisor, delegation("PROJECTS", String.valueOf(brandA), q(minh) + "," + q(lan)))
                .andExpect(status().isOk());
        f.grant(team, supervisor, minh, "VIEW_WORKLOAD", MemberAccessFixture.projects(brandA)).andExpect(status().isOk());
        f.grant(team, supervisor, lan, "VIEW_ANALYTICS", MemberAccessFixture.projects(brandA)).andExpect(status().isOk());
        f.me(team, minh).andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.clientIds", containsInAnyOrder(brandA, projectA1)));

        // The Owner narrows the ceiling to project A1: Minh's delegated row now reaches A1 only.
        f.delegate(team, team.owner(), supervisor, delegation("PROJECTS", String.valueOf(projectA1), q(minh) + "," + q(lan)))
                .andExpect(status().isOk());
        f.me(team, minh).andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("PROJECTS"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.clientIds", containsInAnyOrder(projectA1)))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.source").value("DELEGATED"));

        // The Owner takes Lan out of the group: Lan's delegated row stops applying.
        f.delegate(team, team.owner(), supervisor, delegation("PROJECTS", String.valueOf(projectA1), q(minh)))
                .andExpect(status().isOk());
        f.me(team, lan).andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.source").value("ROLE_DEFAULT"));

        // The Supervisor's own scope moves to brand B: nothing of A is left to pass on.
        f.managed(team, team.owner(), supervisor, MemberAccessFixture.ids(brandB)).andExpect(status().isOk());
        f.me(team, minh).andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.source").value("ROLE_DEFAULT"));
        // The stored row is still there (the Owner sees it as not applying), nothing was deleted behind anyone's back.
        f.list(team, team.owner()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.userId=='" + minh.getId() + "')].permissions.VIEW_WORKLOAD.delegatedRow.mode")
                        .value(org.hamcrest.Matchers.contains("PROJECTS")));
    }

    @Test
    void revokingTheDelegationEndsOnlyTheDelegatedRowsAndKeepsTheOwnersDirectRows() throws Exception {
        f.delegate(team, team.owner(), supervisor, delegation("WORKSPACE", "", q(minh))).andExpect(status().isOk());
        f.grant(team, supervisor, minh, "VIEW_WORKLOAD", MemberAccessFixture.projects(brandA)).andExpect(status().isOk());
        // The Owner's own decision on the same person, another key.
        f.grant(team, team.owner(), minh, "VIEW_ANALYTICS", MemberAccessFixture.projects(brandB)).andExpect(status().isOk());
        // The Owner's decision on the same key wins over the delegated row.
        f.grant(team, team.owner(), minh, "VIEW_CALENDAR", MemberAccessFixture.mode("OFF")).andExpect(status().isOk());

        f.revoke(team, team.owner(), supervisor).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.delegation").value(nullValue()));

        f.me(team, minh).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.source").value("ROLE_DEFAULT"))
                .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.mode").value("PROJECTS"))
                .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.source").value("OWNER"))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.source").value("OWNER"));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessGrant\" WHERE \"workspaceId\" = ? AND \"userId\" = ? "
                + "AND source = 'OWNER_DIRECT'", Integer.class, team.ws(), minh.getId()));
        assertNotNull(jdbc.queryForObject("SELECT \"revokedAt\" FROM \"MemberAccessDelegation\" WHERE \"workspaceId\" = ? "
                + "AND \"supervisorUserId\" = ?", java.sql.Timestamp.class, team.ws(), supervisor.getId()));
        // The revoked Supervisor is back to "no delegation".
        f.grant(team, supervisor, minh, "VIEW_WORKLOAD", MemberAccessFixture.projects(brandA))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1613));
        f.me(team, supervisor).andExpect(jsonPath("$.data.delegation").value(nullValue()));
    }

    @Test
    void demotingTheSupervisorRevokesTheDelegationAndClearsTheManagedProjects() throws Exception {
        f.delegate(team, team.owner(), supervisor, delegation("PROJECTS", String.valueOf(brandA), q(minh))).andExpect(status().isOk());
        f.grant(team, supervisor, minh, "VIEW_WORKLOAD", MemberAccessFixture.projects(brandA)).andExpect(status().isOk());
        // What V89 seeds for an existing ADMIN (Profile OWNER/ADMIN branch): Owner-slot MIGRATION rows.
        for (String key : new String[]{"VIEW_WORKLOAD", "VIEW_MONEY", "EDIT_BRIEF"}) {
            jdbc.update("INSERT INTO \"MemberAccessGrant\" (id, \"workspaceId\", \"userId\", permission, mode, source) "
                    + "VALUES (gen_random_uuid()::text, ?, ?, ?, 'WORKSPACE', 'MIGRATION')", team.ws(), supervisor.getId(), key);
        }
        // An Owner's explicit per-person decision is not a role artefact and stays.
        f.grant(team, team.owner(), supervisor, "VIEW_CALENDAR", MemberAccessFixture.mode("WORKSPACE")).andExpect(status().isOk());
        f.me(team, supervisor).andExpect(jsonPath("$.data.permissions.VIEW_MONEY.mode").value("WORKSPACE"))
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.source").value("MIGRATION"));

        f.changeRole(team, team.owner(), supervisor, WorkspaceRole.MEMBER).andExpect(status().isOk());

        f.me(team, minh).andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.source").value("ROLE_DEFAULT"));
        f.me(team, supervisor).andExpect(jsonPath("$.data.role").value("MEMBER"))
                .andExpect(jsonPath("$.data.managedProjectIds", hasSize(0)))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.source").value("ROLE_DEFAULT"))
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.source").value("ROLE_DEFAULT"))
                .andExpect(jsonPath("$.data.permissions.EDIT_BRIEF.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_BRIEF.source").value("ROLE_DEFAULT"))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.mode").value("WORKSPACE"))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.source").value("OWNER"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessGrant\" WHERE \"workspaceId\" = ? "
                + "AND \"userId\" = ? AND source = 'MIGRATION'", Integer.class, team.ws(), supervisor.getId()));
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessChange\" WHERE \"workspaceId\" = ? "
                + "AND \"targetUserId\" = ? AND kind = 'GRANT_RESET'", Integer.class, team.ws(), supervisor.getId()));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessDelegation\" WHERE \"workspaceId\" = ? "
                + "AND \"supervisorUserId\" = ? AND \"revokedAt\" IS NULL", Integer.class, team.ws(), supervisor.getId()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessChange\" WHERE \"workspaceId\" = ? "
                + "AND \"targetUserId\" = ? AND kind = 'DELEGATION_REVOKED'", Integer.class, team.ws(), supervisor.getId()));
    }

    @Test
    void aMalformedDelegationIsRefused() throws Exception {
        f.delegate(team, team.owner(), supervisor, "{\"allowedPermissions\":[],\"maxMode\":\"WORKSPACE\",\"allEditors\":true}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1614));
        f.delegate(team, team.owner(), supervisor, "{\"allowedPermissions\":[\"VIEW_WORKLOAD\"],\"maxMode\":\"OFF\",\"allEditors\":true}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1614));
        f.delegate(team, team.owner(), supervisor, delegation("PROJECTS", "", q(minh)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1614));
        f.delegate(team, team.owner(), supervisor, delegation("WORKSPACE", String.valueOf(brandA), q(minh)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1614));
        f.delegate(team, team.owner(), supervisor, delegation("WORKSPACE", "", q(otherSupervisor)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1614));
        f.delegate(team, team.owner(), supervisor, delegation("WORKSPACE", "", ""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1614));
        // Delegation goes to a Supervisor only.
        f.delegate(team, team.owner(), minh, delegation("WORKSPACE", "", q(lan)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1612));
        // allEditors covers every Editor, now and later.
        f.delegate(team, team.owner(), supervisor,
                        "{\"allowedPermissions\":[\"VIEW_CALENDAR\"],\"maxMode\":\"OWN\",\"allEditors\":true}")
                .andExpect(status().isOk());
        User newcomer = f.member(team, WorkspaceRole.MEMBER);
        f.grant(team, supervisor, newcomer, "VIEW_CALENDAR", MemberAccessFixture.mode("OFF")).andExpect(status().isOk());
        f.me(team, newcomer).andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.source").value("DELEGATED"));
        // OWN ceiling: projects are beyond it.
        f.grant(team, supervisor, newcomer, "VIEW_CALENDAR", MemberAccessFixture.projects(brandA))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1613));
    }
}
