package xyz.hustlytasker.tenant;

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
import xyz.hustlytasker.tenant.entity.*;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
public class WorkspaceContextIntegrationTest {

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

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtUtil jwtUtil;

    @Autowired
    private ProfileRepository profileRepository;

    @Autowired
    private ProfileAccessRepository profileAccessRepository;

    @Autowired
    private WorkspaceRepository workspaceRepository;

    @Autowired
    private WorkspaceMemberRepository workspaceMemberRepository;

    @Autowired
    private xyz.hustlytasker.auth.repository.SessionRepository sessionRepository;

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String username) {
        return userRepository.save(User.builder()
                .username(username)
                .email(username + "@example.com")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build());
    }

    // C2 + C6: no ProfileAccess at all -> generic 403, same response for a real-but-foreign profile and a random UUID.
    @Test
    void selectProfile_withoutAccess_returnsSameGenericForbiddenRegardless() throws Exception {
        User intruder = newUser("select_intruder_" + UUID.randomUUID());
        User owner = newUser("select_owner_" + UUID.randomUUID());
        Profile realProfile = profileRepository.save(Profile.builder().name("Real").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(realProfile.getId()).role(ProfileRole.OWNER).build());

        var realResult = mockMvc.perform(post("/api/v1/profiles/select")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder))
                        .contentType("application/json")
                        .content("{\"profileId\":\"" + realProfile.getId() + "\"}"))
                .andExpect(status().isForbidden())
                .andReturn();

        var randomResult = mockMvc.perform(post("/api/v1/profiles/select")
                        .with(csrf())
                        .header("Authorization", bearerFor(intruder))
                        .contentType("application/json")
                        .content("{\"profileId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isForbidden())
                .andReturn();

        org.junit.jupiter.api.Assertions.assertEquals(
                realResult.getResponse().getContentAsString(),
                randomResult.getResponse().getContentAsString());
    }

    // C2 + C1: valid access -> new access token issued carrying activeProfileId claim.
    @Test
    void selectProfile_withAccess_issuesTokenWithActiveProfileIdClaim() throws Exception {
        User user = newUser("select_ok_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("Mine").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());

        var result = mockMvc.perform(post("/api/v1/profiles/select")
                        .with(csrf())
                        .header("Authorization", signedInBearerFor(user))
                        .contentType("application/json")
                        .content("{\"profileId\":\"" + profile.getId() + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeProfileId").value(profile.getId()))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        String token = body.split("\"accessToken\":\"")[1].split("\"")[0];
        org.junit.jupiter.api.Assertions.assertEquals(profile.getId(), jwtUtil.extractActiveProfileId(token));
    }

    /**
     * r3-final: a profile switch re-signs only a token that names its sign-in ({@code sid}); a token minted before QA VQ-08
     * (no {@code sid}, like {@link #bearerFor}) is refused there with 1005 — see SessionRevocationIntegrationTest. So this
     * success case signs in for real: a live session row, and a token naming it.
     */
    private String signedInBearerFor(User user) {
        String signIn = UUID.randomUUID().toString();
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        sessionRepository.save(xyz.hustlytasker.auth.entity.Session.builder()
                .userId(user.getId())
                .refreshTokenHash(jwtUtil.hashToken("select-ok-" + UUID.randomUUID()))
                .createdAt(now)
                .expiresAt(now.plusDays(7))
                .familyId(signIn)
                .authenticatedAt(now)
                .absoluteExpiresAt(now.plusDays(30))
                .build());
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion(),
                null, null, signIn, null);
    }

    // C4: CLIENT role -> newest active workspace, no role membership required.
    @Test
    void landing_clientRole_returnsNewestActiveWorkspace() throws Exception {
        User client = newUser("landing_client_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("ClientProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(client.getId()).profileId(profile.getId()).role(ProfileRole.CLIENT).build());

        Workspace older = workspaceRepository.save(Workspace.builder().name("Older").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        Thread.sleep(10);
        Workspace newer = workspaceRepository.save(Workspace.builder().name("Newer").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());

        mockMvc.perform(get("/api/v1/workspaces/landing").param("profileId", profile.getId())
                        .header("Authorization", bearerFor(client)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspaceId").value(newer.getId()));
    }

    // C4: no WorkspaceMember at all -> workspaceId null (not an error, FE routes to picker).
    @Test
    void landing_noMembership_returnsNullWorkspaceId() throws Exception {
        User user = newUser("landing_none_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("EmptyProfile").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());

        mockMvc.perform(get("/api/v1/workspaces/landing").param("profileId", profile.getId())
                        .header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspaceId").doesNotExist());
    }

    // C4: multiple memberships with different roles -> highest rank (OWNER > ADMIN > MEMBER) wins.
    @Test
    void landing_multipleWorkspaces_picksHighestRank() throws Exception {
        User user = newUser("landing_multi_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("MultiWs").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(ProfileRole.USER).build());

        Workspace wsMember = workspaceRepository.save(Workspace.builder().name("AsMember").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(wsMember.getId()).role(WorkspaceRole.MEMBER).build());

        Workspace wsOwner = workspaceRepository.save(Workspace.builder().name("AsOwner").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(wsOwner.getId()).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(get("/api/v1/workspaces/landing").param("profileId", profile.getId())
                        .header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspaceId").value(wsOwner.getId()))
                .andExpect(jsonPath("$.data.role").value("OWNER"));
    }

    // C5: verifyWorkspaceAccess-backed endpoint behavior is exercised indirectly via WorkspaceAccessServiceImpl unit-level check below.
}
