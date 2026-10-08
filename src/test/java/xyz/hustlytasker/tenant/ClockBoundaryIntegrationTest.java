package xyz.hustlytasker.tenant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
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
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.InvitationStatus;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceInvitation;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OC D6 (OPEN_ITEMS N11, OC-31) — mọi QUYẾT ĐỊNH theo thời gian phải đọc bean {@code Clock} (F05 A9), không phải
 * {@code LocalDateTime.now()} trần: cửa sổ khôi phục workspace, quét xoá cứng, hạn lời mời, khoá đăng nhập. Chỗ chỉ đóng dấu
 * thời điểm ({@code respondedAt}, {@code revokedAt}…) cố ý giữ nguyên.
 *
 * <p>Đồng hồ được đóng băng ở một mốc năm 2030 và mọi mốc dữ liệu đặt cách nó đúng ±1 giây. Nhánh "−1 giây" là nhánh ĐỎ trước
 * D6: với đồng hồ thật (2026) các mốc ấy còn ở tương lai nên code cũ quyết định ngược lại. Nhánh "+1 giây" ghim biên còn lại.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ClockBoundaryIntegrationTest {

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

    private static final LocalDateTime FROZEN = LocalDateTime.of(2030, 1, 1, 0, 0, 0);
    private static final String PASSWORD = "Frozen@2030x";
    private static final AtomicInteger IP_SEQ = new AtomicInteger(1);

    @MockitoBean private JavaMailSender javaMailSender;
    @MockitoBean private Clock clock;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceInvitationRepository workspaceInvitationRepository;
    @Autowired private WorkspaceService workspaceService;

    /** Cùng khuôn {@code AuthCleanupSchedulerIntegrationTest.freezeAt}: instant + zone + withZone đều phải stub. */
    @BeforeEach
    void freezeClock() {
        ZoneId zone = ZoneId.systemDefault();
        Instant instant = FROZEN.atZone(zone).toInstant();
        doReturn(instant).when(clock).instant();
        doReturn(zone).when(clock).getZone();
        doAnswer(inv -> Clock.fixed(instant, inv.getArgument(0))).when(clock).withZone(any());
    }

    private String bearerFor(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }

    private User newUser(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder()
                .username(prefix + "_" + suffix)
                .email(prefix + "_" + suffix + "@example.com")
                .password(passwordEncoder.encode(PASSWORD))
                .role(UserRole.USER)
                .emailVerified(true)
                .sessionVersion(0)
                .build());
    }

    private Workspace softDeletedWorkspace(String tag, LocalDateTime hardDeleteAfter) {
        Profile profile = profileRepository.save(Profile.builder().name("D6_" + tag + "_" + UUID.randomUUID()).build());
        return workspaceRepository.save(Workspace.builder().name("D6WS_" + tag + "_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED).deletedAt(hardDeleteAfter.minusDays(30)).hardDeleteAfter(hardDeleteAfter).build());
    }

    private static String freshIp() {
        int n = IP_SEQ.getAndIncrement();
        return "203.0." + (100 + n / 250) + "." + (n % 250 + 1);
    }

    // ---- restoreWorkspace: hardDeleteAfter so với đồng hồ ----------------------------------------------------------------

    @Test
    void restore_oneSecondPastTheWindow_isRejected() throws Exception {
        Workspace ws = softDeletedWorkspace("restore_past", FROZEN.minusSeconds(1));
        User owner = newUser("d6_restore_owner");
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/restore").with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.WORKSPACE_RESTORE_WINDOW_EXPIRED.getCode()));
        assertEquals(WorkspaceStatus.SOFT_DELETED, workspaceRepository.findById(ws.getId()).orElseThrow().getStatus());
    }

    @Test
    void restore_oneSecondBeforeTheWindowEnds_succeeds() throws Exception {
        Workspace ws = softDeletedWorkspace("restore_ok", FROZEN.plusSeconds(1));
        User owner = newUser("d6_restore_owner_ok");
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(owner.getId()).workspaceId(ws.getId()).role(WorkspaceRole.OWNER).build());

        mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/restore").with(csrf()).header("Authorization", bearerFor(owner)))
                .andExpect(status().isOk());
        assertEquals(WorkspaceStatus.ACTIVE, workspaceRepository.findById(ws.getId()).orElseThrow().getStatus());
    }

    // ---- hardDeleteExpiredWorkspaces: quét theo đồng hồ ------------------------------------------------------------------

    @Test
    void hardDeleteSweep_usesTheClock_forTheCutoff() {
        Workspace due = softDeletedWorkspace("sweep_due", FROZEN.minusSeconds(1));
        Workspace notYet = softDeletedWorkspace("sweep_not_yet", FROZEN.plusSeconds(1));

        workspaceService.hardDeleteExpiredWorkspaces();

        assertFalse(workspaceRepository.findById(due.getId()).isPresent(), "hết hạn 1 giây trước mốc đồng hồ ⇒ phải bị xoá");
        assertTrue(workspaceRepository.findById(notYet.getId()).isPresent(), "còn 1 giây ⇒ phải được giữ");
    }

    // ---- acceptInvitation: expiresAt so với đồng hồ ----------------------------------------------------------------------

    private WorkspaceInvitation pendingInvitation(User target, LocalDateTime expiresAt) {
        Profile profile = profileRepository.save(Profile.builder().name("D6inv_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name("D6INV_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).build());
        User inviter = newUser("d6_inviter");
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(inviter.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        return workspaceInvitationRepository.save(WorkspaceInvitation.builder().workspaceId(ws.getId()).invitedUserId(target.getId())
                .invitedById(inviter.getId()).role(WorkspaceRole.MEMBER).token(UUID.randomUUID().toString())
                .status(InvitationStatus.PENDING).expiresAt(expiresAt).build());
    }

    @Test
    void accept_oneSecondAfterExpiry_isRejectedAndLazilyExpired() throws Exception {
        User target = newUser("d6_accept_late");
        WorkspaceInvitation invitation = pendingInvitation(target, FROZEN.minusSeconds(1));

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/accept").with(csrf()).header("Authorization", bearerFor(target)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.INVITATION_EXPIRED.getCode()));
        assertEquals(InvitationStatus.EXPIRED, workspaceInvitationRepository.findById(invitation.getId()).orElseThrow().getStatus());
    }

    @Test
    void accept_oneSecondBeforeExpiry_succeeds() throws Exception {
        User target = newUser("d6_accept_ok");
        WorkspaceInvitation invitation = pendingInvitation(target, FROZEN.plusSeconds(1));

        mockMvc.perform(post("/api/v1/invitations/" + invitation.getId() + "/accept").with(csrf()).header("Authorization", bearerFor(target)))
                .andExpect(status().isOk());
        assertEquals(InvitationStatus.ACCEPTED, workspaceInvitationRepository.findById(invitation.getId()).orElseThrow().getStatus());
    }

    // ---- login: lockedUntil so với đồng hồ -------------------------------------------------------------------------------

    @Test
    void login_oneSecondAfterTheLockLifts_isAllowed() throws Exception {
        User user = newUser("d6_lock_lifted");
        user.setLockedUntil(FROZEN.minusSeconds(1));
        userRepository.save(user);

        mockMvc.perform(post("/api/auth/login").with(csrf()).header("X-Forwarded-For", freshIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailOrUsername\":\"" + user.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void login_oneSecondBeforeTheLockLifts_isRefused() throws Exception {
        User user = newUser("d6_lock_held");
        user.setLockedUntil(FROZEN.plusSeconds(1));
        userRepository.save(user);

        mockMvc.perform(post("/api/auth/login").with(csrf()).header("X-Forwarded-For", freshIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailOrUsername\":\"" + user.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_CREDENTIALS.getCode()));
    }
}
