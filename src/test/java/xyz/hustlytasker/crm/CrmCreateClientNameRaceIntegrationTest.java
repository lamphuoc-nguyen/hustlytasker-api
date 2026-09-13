package xyz.hustlytasker.crm;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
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
import xyz.hustlytasker.client.repository.ClientRepository;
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

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * F15 Giai đoạn D — the race {@code withClientNameLock}'s own javadoc calls out (D5, msg#14-15): two admins
 * creating a client with the SAME name under the SAME parent (same profile) at the same instant. Without
 * {@code ProjectRepository.acquireAdvisoryLock}'s {@code pg_advisory_xact_lock} serializing the two
 * transactions, both could read "no duplicate yet" before either commits and end up with two sibling
 * {@code Client} rows sharing one name — same shape as
 * {@code FinanceDepositClampRaceIntegrationTest}/{@code PayrollBonusCalculationRaceIntegrationTest}.
 *
 * <p>Because {@code pg_advisory_xact_lock} BLOCKS (not {@code pg_try_advisory_xact_lock}), the loser here
 * doesn't need a retry loop like the finance deposit race does — it simply waits for the winner's
 * transaction to commit, then re-reads siblings under its own held lock and deterministically sees the
 * winner's already-committed row, so exactly one request wins and the other always fails with
 * {@code CRM_CLIENT_DUPLICATE_NAME} on the very first attempt.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class CrmCreateClientNameRaceIntegrationTest {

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
    @Autowired private xyz.hustlytasker.tenant.repository.ProfileAccessRepository profileAccessRepository;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    @Test
    void twoConcurrentCreatesWithTheSameNameAndParent_exactlyOneWins() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("F15NameRaceProfile_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("F15NameRace_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());

        User adminA = userRepository.save(User.builder().username("f15_race_admin_a_" + UUID.randomUUID())
                .email("f15racea@example.com").role(UserRole.USER).sessionVersion(0).build());
        User adminB = userRepository.save(User.builder().username("f15_race_admin_b_" + UUID.randomUUID())
                .email("f15raceb@example.com").role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(adminA.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(adminB.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        // AF B5 (OPEN_ITEMS N46 (a)): tạo client nay đòi Profile ADMIN — fixture cũ chỉ cấp Workspace ADMIN nên cả hai lượt 403 và
        // test đua không còn đua gì. Cấp ProfileRole.ADMIN cho cả hai; luật mới ghim ở ProfileLevelWriteRoleIntegrationTest.
        for (User admin : java.util.List.of(adminA, adminB)) {
            profileAccessRepository.save(xyz.hustlytasker.tenant.entity.ProfileAccess.builder()
                    .userId(admin.getId()).profileId(profile.getId()).role(xyz.hustlytasker.tenant.entity.ProfileRole.ADMIN).build());
        }

        String sameName = "Racing Client " + UUID.randomUUID();
        String body = "{\"name\":\"" + sameName + "\"}";

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch startingGate = new CountDownLatch(1);
        try {
            Future<Integer> futureA = pool.submit(() -> {
                startingGate.await();
                return postCreateClient(ws.getId(), bearerFor(adminA), body);
            });
            Future<Integer> futureB = pool.submit(() -> {
                startingGate.await();
                return postCreateClient(ws.getId(), bearerFor(adminB), body);
            });

            startingGate.countDown();
            int statusA = futureA.get(20, TimeUnit.SECONDS);
            int statusB = futureB.get(20, TimeUnit.SECONDS);

            List<Integer> statuses = List.of(statusA, statusB);
            assertEquals(1, statuses.stream().filter(s -> s == 200).count(),
                    "exactly one of the two concurrent same-name creates must succeed");
            assertEquals(1, statuses.stream().filter(s -> s == 400).count(),
                    "the loser must see CRM_CLIENT_DUPLICATE_NAME (400), not a silent duplicate row");
        } finally {
            pool.shutdown();
        }

        long rowsWithThatName = clientRepository.findByProfileIdAndParentIdIsNullAndStatus(profile.getId(), "ACTIVE")
                .stream().filter(c -> sameName.equals(c.getName())).count();
        assertTrue(rowsWithThatName == 1, "the advisory lock must prevent two sibling rows sharing one name");
    }

    private int postCreateClient(String workspaceId, String bearer, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + workspaceId + "/crm/clients")
                        .with(csrf()).header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getStatus();
    }
}
