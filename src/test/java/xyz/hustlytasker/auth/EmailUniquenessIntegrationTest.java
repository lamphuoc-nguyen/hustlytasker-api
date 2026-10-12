package xyz.hustlytasker.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.dto.request.SignupRequest;
import xyz.hustlytasker.auth.service.AuthService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * QA R1 VQ-35 (ACC-29): two accounts could be stored with the same e-mail, after which {@code UserRepository.findByEmail} threw
 * {@code IncorrectResultSizeDataAccessException} for every login, password reset and Google sign-in of that address.
 *
 * <p>Owner decision (2026-10-09): one account per e-mail — writers store it trimmed and lower-cased, look-ups ignore case, a
 * duplicate (including one that loses a race at the database) is the business error 1002, and V78 adds a UNIQUE index on
 * {@code lower(email)} without ever failing a deploy that already holds duplicates. Accounts are never merged or deleted.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
// print = NONE: a failing MockMvc call would otherwise dump request headers (session cookies, bearer tokens) into the log.
@AutoConfigureMockMvc(print = org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint.NONE)
@Testcontainers
class EmailUniquenessIntegrationTest {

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

    private static final String PASSWORD = "OldPass@2026x";
    private static final String INDEX = "User_email_lower_key";
    private static final String V78 = "db/migration/V78__user_email_unique_lower.sql";
    /** Signup is capped at 5 an hour per IP: every attempt comes from its own documentation address (RFC 5737). */
    private static final AtomicInteger NEXT_IP = new AtomicInteger();

    @MockitoBean private JavaMailSender javaMailSender;

    @Autowired private MockMvc mockMvc;
    @Autowired private AuthService authService;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbc;

    private static String nextIp() {
        int n = NEXT_IP.incrementAndGet();
        return "203.0." + (113 + n / 250) + "." + (n % 250 + 1);
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private User saveUser(String username, String email) {
        return userRepository.saveAndFlush(User.builder()
                .username(username)
                .email(email)
                .password(passwordEncoder.encode(PASSWORD))
                .role(UserRole.USER)
                .emailVerified(true)
                .sessionVersion(0)
                .build());
    }

    /** Writes an e-mail exactly as given, the way rows written before V78 / by older code may look. */
    private void forceEmail(String userId, String email) {
        jdbc.update("UPDATE \"User\" SET email = ? WHERE id = ?", email, userId);
    }

    private int accountsWithEmail(String email) {
        return jdbc.queryForObject("SELECT count(*) FROM \"User\" WHERE lower(email) = lower(?)", Integer.class, email);
    }

    private boolean indexExists() {
        return jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE schemaname = 'public' AND indexname = ?",
                Integer.class, INDEX) == 1;
    }

    private void runV78() throws Exception {
        jdbc.execute(new ClassPathResource(V78).getContentAsString(StandardCharsets.UTF_8));
    }

    // ---- Writers ------------------------------------------------------------------------------------------------------

    /** A row stored with capitals by older code must still block a signup of the same address in lower case. */
    @Test
    void vq35_signupOfAnAddressAlreadyStoredInAnotherCaseIsRefusedWith1002() throws Exception {
        String id = shortId();
        User existing = saveUser("vq35_existing_" + id, "vq35_case_" + id + "@example.com");
        forceEmail(existing.getId(), "VQ35_Case_" + id + "@Example.com");

        mockMvc.perform(post("/api/auth/signup").header("X-Forwarded-For", nextIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"vq35_new_" + id + "\",\"email\":\"vq35_case_" + id + "@example.com\","
                                + "\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.USER_ALREADY_EXISTS.getCode()));

        assertEquals(1, accountsWithEmail("vq35_case_" + id + "@example.com"));
    }

    @Test
    void vq35_signupStoresTheEmailTrimmedAndLowerCased() throws Exception {
        String id = shortId();
        authService.signup(new SignupRequest("vq35_norm_" + id, "VQ35_Norm_" + id + "@Example.COM", PASSWORD, null),
                nextIp(), "http://localhost");

        assertEquals("vq35_norm_" + id + "@example.com", jdbc.queryForObject(
                "SELECT email FROM \"User\" WHERE username = ?", String.class, "vq35_norm_" + id));
    }

    /**
     * Two signups for one address at the same time: exactly one account, and the loser gets the business error rather than a
     * constraint violation. Several rounds, so at least some of them really overlap (BCrypt sits between the existence check
     * and the insert).
     */
    @Test
    void vq35_concurrentSignupsForOneEmailLeaveExactlyOneAccount() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 4; round++) {
                String id = shortId();
                String email = "vq35_race_" + id + "@example.com";
                CountDownLatch start = new CountDownLatch(1);
                List<Future<Object>> outcomes = new ArrayList<>();
                for (int i = 0; i < 2; i++) {
                    String username = "vq35_race_" + id + "_" + i;
                    String ip = nextIp();
                    outcomes.add(pool.submit(() -> {
                        start.await();
                        try {
                            authService.signup(new SignupRequest(username, email, PASSWORD, null), ip, "http://localhost");
                            return "created";
                        } catch (Exception e) {
                            return e;
                        }
                    }));
                }
                start.countDown();

                int created = 0;
                for (Future<Object> outcome : outcomes) {
                    Object result = outcome.get(60, TimeUnit.SECONDS);
                    if ("created".equals(result)) {
                        created++;
                    } else {
                        assertTrue(result instanceof AppException app && app.getErrorCode() == ErrorCode.USER_ALREADY_EXISTS,
                                "round " + round + ": the losing signup must fail with USER_ALREADY_EXISTS, got " + result);
                    }
                }
                assertEquals(1, created, "round " + round + ": exactly one signup wins");
                assertEquals(1, accountsWithEmail(email), "round " + round + ": exactly one account holds the address");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** The database is the last line: any writer, any case. */
    @Test
    void vq35_theDatabaseRefusesASecondAccountForTheSameAddressInAnyCase() {
        String id = shortId();
        saveUser("vq35_db_a_" + id, "vq35_db_" + id + "@example.com");

        assertThrows(DataIntegrityViolationException.class,
                () -> saveUser("vq35_db_b_" + id, "VQ35_DB_" + id + "@EXAMPLE.COM"));
        assertEquals(1, accountsWithEmail("vq35_db_" + id + "@example.com"));
    }

    // ---- Look-ups when production already holds duplicates (V78 then skips the index) ------------------------------

    @Test
    void vq35_lookupsAreCaseInsensitiveAndDeterministicWhenLegacyDuplicatesExist() throws Exception {
        String id = shortId();
        String email = "vq35_legacy_" + id + "@example.com";
        jdbc.execute("DROP INDEX IF EXISTS \"" + INDEX + "\"");
        User older = null;
        User newer = null;
        try {
            older = saveUser("vq35_legacy_old_" + id, email);
            newer = saveUser("vq35_legacy_new_" + id, "tmp_" + id + "@example.com");
            forceEmail(newer.getId(), email);
            jdbc.update("UPDATE \"User\" SET \"createdAt\" = now() - interval '1 day' WHERE id = ?", older.getId());
            assertEquals(2, accountsWithEmail(email), "precondition: two accounts share the address");

            String olderId = older.getId();
            for (String asTyped : new String[]{email, "VQ35_Legacy_" + id + "@Example.com", "  " + email + "  "}) {
                var found = assertDoesNotThrow(() -> userRepository.findByEmail(asTyped), "look-up must not blow up on duplicates");
                assertEquals(olderId, found.orElseThrow().getId(), "the oldest account wins, every time, for '" + asTyped + "'");
            }

            // Login by that address resolves to the same account instead of a 500.
            mockMvc.perform(post("/api/auth/login").header("X-Forwarded-For", nextIp())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"emailOrUsername\":\"" + email.toUpperCase() + "\",\"password\":\"" + PASSWORD + "\"}"))
                    .andExpect(status().isOk());
        } finally {
            if (newer != null) {
                forceEmail(newer.getId(), "vq35_cleanup_" + newer.getId() + "@example.com");
            }
            runV78();
        }
        assertTrue(indexExists(), "the index is back once the duplicate is gone");
    }

    // ---- V78 itself -----------------------------------------------------------------------------------------------------

    @Test
    void vq35_v78NeverFailsADeployThatHoldsDuplicates_andCreatesTheIndexOnceTheyAreGone() throws Exception {
        String id = shortId();
        jdbc.execute("DROP INDEX IF EXISTS \"" + INDEX + "\"");
        User second = null;
        try {
            saveUser("vq35_mig_a_" + id, "vq35_mig_" + id + "@example.com");
            second = saveUser("vq35_mig_b_" + id, "tmp_mig_" + id + "@example.com");
            forceEmail(second.getId(), "VQ35_Mig_" + id + "@example.com");

            assertDoesNotThrow(this::runV78, "duplicates must only produce a WARNING, never a failed migration");
            assertFalse(indexExists(), "with duplicates present the unique index is not created");

            forceEmail(second.getId(), "vq35_mig_fixed_" + id + "@example.com");
            runV78();
            assertTrue(indexExists());
            String definition = jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = ?", String.class, INDEX);
            assertTrue(definition.contains("UNIQUE") && definition.contains("lower(email)"), definition);
        } finally {
            if (second != null && !indexExists()) {
                forceEmail(second.getId(), "vq35_cleanup_" + second.getId() + "@example.com");
                runV78();
            }
        }
    }
}
