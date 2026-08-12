package xyz.hustlytasker.tenant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.UUID;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
public class WorkspaceHardDeleteIntegrationTest {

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
    private WorkspaceService workspaceService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProfileRepository profileRepository;

    @Autowired
    private WorkspaceRepository workspaceRepository;

    @Autowired
    private WorkspaceMemberRepository workspaceMemberRepository;

    private User newUser(String username) {
        return userRepository.save(User.builder()
                .username(username)
                .email(username + "@example.com")
                .role(UserRole.USER)
                .sessionVersion(0)
                .build());
    }

    // F2 + F3: SOFT_DELETED workspace past its 30-day hardDeleteAfter window is permanently removed.
    @Test
    void hardDeleteExpiredWorkspaces_pastWindow_deletesWorkspace() {
        Profile profile = profileRepository.save(Profile.builder().name("F2Profile").build());
        Workspace expired = workspaceRepository.save(Workspace.builder()
                .name("F2Expired").profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(LocalDateTime.now().minusDays(31))
                .hardDeleteAfter(LocalDateTime.now().minusDays(1))
                .build());

        int deletedCount = workspaceService.hardDeleteExpiredWorkspaces();

        org.junit.jupiter.api.Assertions.assertTrue(deletedCount >= 1);
        org.junit.jupiter.api.Assertions.assertTrue(workspaceRepository.findById(expired.getId()).isEmpty());
    }

    // F2 + F4: a workspace still inside the 30-day window must not be touched by the job.
    @Test
    void hardDeleteExpiredWorkspaces_withinWindow_leavesWorkspaceUntouched() {
        Profile profile = profileRepository.save(Profile.builder().name("F2WithinProfile").build());
        Workspace stillInWindow = workspaceRepository.save(Workspace.builder()
                .name("F2StillInWindow").profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(LocalDateTime.now().minusDays(1))
                .hardDeleteAfter(LocalDateTime.now().plusDays(29))
                .build());

        workspaceService.hardDeleteExpiredWorkspaces();

        org.junit.jupiter.api.Assertions.assertTrue(workspaceRepository.findById(stillInWindow.getId()).isPresent());
    }

    // F2: an ACTIVE workspace is never a candidate for hard-delete, regardless of stray hardDeleteAfter data.
    @Test
    void hardDeleteExpiredWorkspaces_activeWorkspace_isNeverTouched() {
        Profile profile = profileRepository.save(Profile.builder().name("F2ActiveProfile").build());
        Workspace active = workspaceRepository.save(Workspace.builder()
                .name("F2Active").profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE)
                .build());

        workspaceService.hardDeleteExpiredWorkspaces();

        org.junit.jupiter.api.Assertions.assertTrue(workspaceRepository.findById(active.getId()).isPresent());
    }

    // F4: cascade removes the WorkspaceMember rows of a hard-deleted workspace (DB FK ON DELETE CASCADE).
    @Test
    void hardDeleteExpiredWorkspaces_cascadesToWorkspaceMembers() {
        User user = newUser("f2_member_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("F2CascadeProfile").build());
        Workspace expired = workspaceRepository.save(Workspace.builder()
                .name("F2Cascade").profileId(profile.getId())
                .status(WorkspaceStatus.SOFT_DELETED)
                .deletedAt(LocalDateTime.now().minusDays(31))
                .hardDeleteAfter(LocalDateTime.now().minusDays(1))
                .build());
        WorkspaceMember member = workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(expired.getId()).role(WorkspaceRole.OWNER).build());

        workspaceService.hardDeleteExpiredWorkspaces();

        org.junit.jupiter.api.Assertions.assertTrue(workspaceMemberRepository.findById(member.getId()).isEmpty());
    }
}
