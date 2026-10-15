package xyz.hustlytasker.tenant.access;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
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

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V89 (SPEC.md §2.1.5): the seed for members that exist when R0 ships, run against data the way it runs on the real
 * database (the migration already ran on the empty schema at startup; the test inserts members, then runs the file's SQL):
 *
 * <ul>
 *   <li>OWNER: nothing; MEMBER: nothing;</li>
 *   <li>every ADMIN: the three views at WORKSPACE (source MIGRATION);</li>
 *   <li>ADMIN who is Profile OWNER/ADMIN of THIS workspace's profile: plus money and the three D1 edits;</li>
 *   <li>ADMIN without that Profile role (USER, none, or admin of another profile only): no money, no edits (Q2 default);</li>
 *   <li>one MIGRATION_SEED change row per seeded person; a re-run adds nothing and never re-creates a row the Owner reset.</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class MemberAccessMigrationSeedTest {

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

    private void runV89() throws Exception {
        String sql = new ClassPathResource("db/migration/V89__member_access_seed_existing.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        jdbc.execute(sql);
    }

    private Map<String, String> seeded(MemberAccessFixture.Team team, User user) {
        Map<String, String> result = new TreeMap<>();
        jdbc.queryForList("SELECT permission, mode, source FROM \"MemberAccessGrant\" WHERE \"workspaceId\" = ? AND \"userId\" = ?",
                team.ws(), user.getId()).forEach(row -> {
            assertEquals("MIGRATION", row.get("source"));
            result.put((String) row.get("permission"), (String) row.get("mode"));
        });
        return result;
    }

    private int seedRows(MemberAccessFixture.Team team, User user) {
        return jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessChange\" WHERE \"workspaceId\" = ? AND \"targetUserId\" = ? "
                + "AND kind = 'MIGRATION_SEED'", Integer.class, team.ws(), user.getId());
    }

    @Test
    void theSeedFollowsTheMatrixAndIsIdempotent() throws Exception {
        MemberAccessFixture.Team team = f.team();
        MemberAccessFixture.Team otherTeam = f.team();
        User adminProfileAdmin = f.member(team, WorkspaceRole.ADMIN);
        f.profileRole(team.profile(), adminProfileAdmin, ProfileRole.ADMIN);
        User adminProfileOwner = f.member(team, WorkspaceRole.ADMIN);
        f.profileRole(team.profile(), adminProfileOwner, ProfileRole.OWNER);
        User adminProfileUser = f.member(team, WorkspaceRole.ADMIN);       // Profile USER (fixture default)
        User adminNoProfile = f.user("admin_noprofile");
        f.join(team.workspace(), adminNoProfile, WorkspaceRole.ADMIN);
        User adminElsewhere = f.user("admin_elsewhere");                    // Profile ADMIN of ANOTHER profile only
        f.join(team.workspace(), adminElsewhere, WorkspaceRole.ADMIN);
        f.profileRole(otherTeam.profile(), adminElsewhere, ProfileRole.ADMIN);
        User editor = f.member(team, WorkspaceRole.MEMBER);

        runV89();

        Map<String, String> full = new TreeMap<>(Map.of("VIEW_WORKLOAD", "WORKSPACE", "VIEW_CALENDAR", "WORKSPACE",
                "VIEW_ANALYTICS", "WORKSPACE", "VIEW_MONEY", "WORKSPACE", "EDIT_BRIEF", "WORKSPACE", "EDIT_LINKS", "WORKSPACE",
                "EDIT_CONTACTS", "WORKSPACE"));
        Map<String, String> viewsOnly = new TreeMap<>(Map.of("VIEW_WORKLOAD", "WORKSPACE", "VIEW_CALENDAR", "WORKSPACE",
                "VIEW_ANALYTICS", "WORKSPACE"));
        assertEquals(Map.of(), seeded(team, team.owner()));
        assertEquals(Map.of(), seeded(team, editor));
        assertEquals(full, seeded(team, adminProfileAdmin));
        assertEquals(full, seeded(team, adminProfileOwner));
        assertEquals(viewsOnly, seeded(team, adminProfileUser));
        assertEquals(viewsOnly, seeded(team, adminNoProfile));
        assertEquals(viewsOnly, seeded(team, adminElsewhere));
        for (User admin : List.of(adminProfileAdmin, adminProfileOwner, adminProfileUser, adminNoProfile, adminElsewhere)) {
            assertEquals(1, seedRows(team, admin));
        }
        assertEquals(0, seedRows(team, team.owner()));
        assertEquals(0, seedRows(team, editor));
        String after = jdbc.queryForObject("SELECT \"after\"::text FROM \"MemberAccessChange\" WHERE \"workspaceId\" = ? "
                + "AND \"targetUserId\" = ? AND kind = 'MIGRATION_SEED'", String.class, team.ws(), adminProfileUser.getId());
        assertTrue(after.contains("\"VIEW_WORKLOAD\": \"WORKSPACE\"") && !after.contains("VIEW_MONEY"), after);

        // The API reads them as the Owner's slot, labelled MIGRATION; the Profile-USER admin has no money.
        f.me(team, adminProfileUser).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.mode").value("WORKSPACE"))
                .andExpect(jsonPath("$.data.permissions.VIEW_WORKLOAD.source").value("MIGRATION"))
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.EDIT_BRIEF.mode").value("OFF"));
        f.me(team, adminProfileAdmin).andExpect(jsonPath("$.data.permissions.VIEW_MONEY.mode").value("WORKSPACE"))
                .andExpect(jsonPath("$.data.permissions.EDIT_CONTACTS.source").value("MIGRATION"));

        // Re-run: nothing new.
        int grants = jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessGrant\"", Integer.class);
        int changes = jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessChange\"", Integer.class);
        runV89();
        assertEquals(grants, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessGrant\"", Integer.class));
        assertEquals(changes, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessChange\"", Integer.class));

        // The Owner resets a migrated row to the role default; a later re-run never brings it back.
        f.reset(team, team.owner(), adminProfileAdmin, "VIEW_MONEY").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.mode").value("OFF"))
                .andExpect(jsonPath("$.data.permissions.VIEW_MONEY.source").value("ROLE_DEFAULT"));
        runV89();
        assertTrue(!seeded(team, adminProfileAdmin).containsKey("VIEW_MONEY"));

        // The Owner overrides a migrated row: it becomes an ordinary Owner row (no second row in the slot).
        f.grant(team, team.owner(), adminProfileUser, "VIEW_CALENDAR", MemberAccessFixture.mode("OFF")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.VIEW_CALENDAR.source").value("OWNER"));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessGrant\" WHERE \"workspaceId\" = ? AND \"userId\" = ? "
                + "AND permission = 'VIEW_CALENDAR'", Integer.class, team.ws(), adminProfileUser.getId()));
    }

    @Test
    void theSchemaRefusesOwnOnMoneyAndADelegatedRowWithoutDelegation() {
        MemberAccessFixture.Team team = f.team();
        User admin = f.member(team, WorkspaceRole.ADMIN);
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update("INSERT INTO \"MemberAccessGrant\" (id, \"workspaceId\", \"userId\", permission, mode, source) "
                        + "VALUES (gen_random_uuid()::text, ?, ?, 'VIEW_MONEY', 'OWN', 'OWNER_DIRECT')", team.ws(), admin.getId()));
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update("INSERT INTO \"MemberAccessGrant\" (id, \"workspaceId\", \"userId\", permission, mode, source) "
                        + "VALUES (gen_random_uuid()::text, ?, ?, 'VIEW_WORKLOAD', 'OWN', 'DELEGATED')", team.ws(), admin.getId()));
        // Leaving the workspace removes the person's access rows with the membership.
        jdbc.update("INSERT INTO \"MemberAccessGrant\" (id, \"workspaceId\", \"userId\", permission, mode, source) "
                + "VALUES (gen_random_uuid()::text, ?, ?, 'VIEW_WORKLOAD', 'OWN', 'OWNER_DIRECT')", team.ws(), admin.getId());
        jdbc.update("DELETE FROM \"WorkspaceMember\" WHERE \"workspaceId\" = ? AND \"userId\" = ?", team.ws(), admin.getId());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM \"MemberAccessGrant\" WHERE \"workspaceId\" = ? AND \"userId\" = ?",
                Integer.class, team.ws(), admin.getId()));
    }
}
