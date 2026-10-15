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
import xyz.hustlytasker.tenant.access.repository.MemberAccessChangeRepository;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.List;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P02 + P03 (master plan F1, SPEC.md §6 R0): two Editors of the same role are configured independently; granting Workload on
 * one project opens nothing else (no Calendar/Analytics of the team, no money, no edits); every mode (OFF / OWN / PROJECTS /
 * WORKSPACE) is stored and read back; an explicit OFF is never turned back on by the role default; "Use role default"
 * removes the Owner's row; decisions survive a new login.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class MemberAccessPerPersonIntegrationTest {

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
    @Autowired private MemberAccessChangeRepository changeRepository;
    @Autowired private JdbcTemplate jdbc;

    private MemberAccessFixture f;

    @BeforeEach
    void setUp() {
        f = new MemberAccessFixture(mockMvc, jwtUtil, userRepository, profileRepository, profileAccessRepository,
                workspaceRepository, workspaceMemberRepository, jdbc);
    }

    // P02
    @Test
    void twoEditorsAreIndependentAndWorkloadOnOneProjectOpensNothingElse() throws Exception {
        MemberAccessFixture.Team team = f.team();
        User minh = f.member(team, WorkspaceRole.MEMBER);
        User lan = f.member(team, WorkspaceRole.MEMBER);
        int dentalSale = f.client(team.profile(), "DentalSale", null);
        int dentalVideos = f.client(team.profile(), "DentalSale videos", dentalSale);

        f.grant(team, team.owner(), minh, "VIEW_WORKLOAD", MemberAccessFixture.projects(dentalSale))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(minh.getId()))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("PROJECTS"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.source").value("OWNER"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.ownerRow.clientIds", containsInAnyOrder(dentalSale)));

        f.me(team, minh).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("PROJECTS"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.clientIds", containsInAnyOrder(dentalSale, dentalVideos)))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_BRIEF.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_LINKS.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_CONTACTS.mode").value("OFF"));
        f.me(team, lan).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.source").value("ROLE_DEFAULT"));

        // Different settings for the second editor do not touch the first.
        f.grant(team, team.owner(), lan, "VIEW_CALENDAR", MemberAccessFixture.mode("WORKSPACE")).andExpect(status().isOk());
        f.me(team, lan).andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.mode").value("WORKSPACE"));
        f.me(team, minh).andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.mode").value("OWN"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("PROJECTS"));
    }

    // P03
    @Test
    void everyModeIsStoredAndAnExplicitOffIsNeverOverriddenByTheRoleDefault() throws Exception {
        MemberAccessFixture.Team team = f.team();
        User editor = f.member(team, WorkspaceRole.MEMBER);
        User supervisor = f.member(team, WorkspaceRole.ADMIN);
        int brand = f.client(team.profile(), "Brand", null);

        for (String mode : List.of("OFF", "OWN", "WORKSPACE")) {
            f.grant(team, team.owner(), editor, "VIEW_ANALYTICS", MemberAccessFixture.mode(mode)).andExpect(status().isOk());
            f.me(team, editor).andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.mode").value(mode))
                    .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.source").value("OWNER"));
        }
        f.grant(team, team.owner(), editor, "VIEW_ANALYTICS", MemberAccessFixture.projects(brand)).andExpect(status().isOk());
        f.me(team, editor).andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.mode").value("PROJECTS"));

        // An explicit OFF on a Supervisor with managed projects stays OFF — the role default would have given PROJECTS.
        f.managed(team, team.owner(), supervisor, MemberAccessFixture.ids(brand)).andExpect(status().isOk());
        f.grant(team, team.owner(), supervisor, "VIEW_CALENDAR", MemberAccessFixture.mode("OFF")).andExpect(status().isOk());
        f.me(team, supervisor)
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.source").value("OWNER"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("PROJECTS"));

        // The Owner's list tells "explicit OFF" and "use role default" apart.
        f.list(team, team.owner()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.userId=='" + supervisor.getId() + "')].permissions.VIEW_CALENDAR.ownerRow.mode")
                        .value("OFF"))
                .andExpect(jsonPath("$.data[?(@.userId=='" + supervisor.getId() + "')].permissions.VIEW_WORKLOAD.ownerRow")
                        .value(org.hamcrest.Matchers.contains(nullValue())));

        // Use role default: the Owner's row goes, the role default comes back.
        f.reset(team, team.owner(), supervisor, "VIEW_CALENDAR").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.mode").value("PROJECTS"))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.source").value("ROLE_DEFAULT"))
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.ownerRow").value(nullValue()));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessGrant\" WHERE \"workspaceId\" = ? AND \"userId\" = ? "
                + "AND permission = 'VIEW_CALENDAR'", Integer.class, team.ws(), supervisor.getId()));

        // A new login (fresh token, new session version) reads the same decisions.
        User reloaded = userRepository.findById(editor.getId()).orElseThrow();
        reloaded.setSessionVersion(reloaded.getSessionVersion() + 1);
        userRepository.save(reloaded);
        f.me(team, reloaded).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.mode").value("PROJECTS"))
                .andExpect(jsonPath("$.data.permissions.VIEW_ANALYTICS.clientIds", containsInAnyOrder(brand)));

        // Every write is logged: 4 sets + 1 set on the supervisor's calendar + 1 reset (the managed list is a SCOPE_SET).
        assertEquals(4, changeRepository.findByWorkspaceIdAndTargetUserIdOrderByCreatedAtAsc(team.ws(), editor.getId()).size());
        assertEquals(List.of("SCOPE_SET", "GRANT_SET", "GRANT_RESET"),
                changeRepository.findByWorkspaceIdAndTargetUserIdOrderByCreatedAtAsc(team.ws(), supervisor.getId()).stream()
                        .map(c -> c.getKind()).toList());
    }

    @Test
    void badRequestsAndBadTargetsAreRefusedWithTheirOwnCodes() throws Exception {
        MemberAccessFixture.Team team = f.team();
        MemberAccessFixture.Team otherTeam = f.team();
        User editor = f.member(team, WorkspaceRole.MEMBER);
        User coOwner = f.member(team, WorkspaceRole.OWNER);
        int brand = f.client(team.profile(), "Brand", null);
        int foreign = f.client(otherTeam.profile(), "Foreign", null);

        // 1611
        f.grant(team, team.owner(), editor, "VIEW_EVERYTHING", MemberAccessFixture.mode("WORKSPACE"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1611));
        f.grant(team, team.owner(), editor, "VIEW_WORKLOAD", MemberAccessFixture.mode("SOME"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1611));
        f.grant(team, team.owner(), editor, "VIEW_MONEY", MemberAccessFixture.mode("OWN"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1611));
        f.grant(team, team.owner(), editor, "EDIT_BRIEF", MemberAccessFixture.mode("OWN"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1611));
        f.grant(team, team.owner(), editor, "VIEW_WORKLOAD", "{\"mode\":\"PROJECTS\",\"clientIds\":[]}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1611));
        f.grant(team, team.owner(), editor, "VIEW_WORKLOAD", MemberAccessFixture.projects(foreign))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1611));
        f.grant(team, team.owner(), editor, "VIEW_WORKLOAD", "{\"mode\":\"WORKSPACE\",\"clientIds\":[" + brand + "]}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1611));
        // 1612: an Owner is never narrowed, nobody grants themself, a stranger is no target.
        f.grant(team, team.owner(), coOwner, "VIEW_WORKLOAD", MemberAccessFixture.mode("OFF"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1612));
        f.grant(team, team.owner(), team.owner(), "VIEW_WORKLOAD", MemberAccessFixture.mode("OFF"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1612));
        f.grant(team, team.owner(), otherTeam.owner(), "VIEW_WORKLOAD", MemberAccessFixture.mode("OFF"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1612));
        // An Editor writes nothing: the generic refusal.
        f.grant(team, editor, coOwner, "VIEW_WORKLOAD", MemberAccessFixture.mode("OFF"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));
        f.list(team, editor).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1103));

        // Nothing above was stored.
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessGrant\" WHERE \"workspaceId\" = ?",
                Integer.class, team.ws()));
        // The money key stays OFF by default even with every view opened.
        f.grant(team, team.owner(), editor, "VIEW_ANALYTICS", MemberAccessFixture.mode("WORKSPACE")).andExpect(status().isOk());
        f.me(team, editor).andExpect(jsonPath("$.data.permissions.VIEW_MONEY.mode").value("OFF"));
    }
}
