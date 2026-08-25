package xyz.hustlytasker.tenant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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
public class ProfileIntegrationTest {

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

    @Test
    void createProfile_grantsOwnerAccessToCreator() throws Exception {
        User user = newUser("owner_" + UUID.randomUUID());

        mockMvc.perform(post("/api/v1/profiles")
                        .with(csrf())
                        .header("Authorization", bearerFor(user))
                        .contentType("application/json")
                        .content("{\"name\":\"Acme Agency\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Acme Agency"))
                .andExpect(jsonPath("$.data.role").value("OWNER"));

        // B4-adjacent: verify the DB side effect (ProfileAccess row), not just the HTTP shape
        var access = profileAccessRepository.findByUserId(user.getId());
        org.junit.jupiter.api.Assertions.assertEquals(1, access.size());
        org.junit.jupiter.api.Assertions.assertEquals(ProfileRole.OWNER, access.get(0).getRole());
    }

    @Test
    void getMyProfiles_listsOnlyProfilesUserHasAccessTo() throws Exception {
        User user = newUser("lister_" + UUID.randomUUID());
        User otherUser = newUser("other_" + UUID.randomUUID());

        Profile ownProfile = profileRepository.save(Profile.builder().name("Mine").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(ownProfile.getId()).role(ProfileRole.ADMIN).build());

        Profile otherProfile = profileRepository.save(Profile.builder().name("NotMine").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(otherUser.getId()).profileId(otherProfile.getId()).role(ProfileRole.OWNER).build());

        mockMvc.perform(get("/api/v1/profiles/me").header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].name").value("Mine"))
                .andExpect(jsonPath("$.data[0].role").value("ADMIN"));
    }

    @Test
    void getProfileWorkspaces_onlyReturnsActiveOnes() throws Exception {
        User user = newUser("wsviewer_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("WithWorkspaces").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId()).role(ProfileRole.OWNER).build());

        workspaceRepository.save(Workspace.builder().name("Active WS").profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceRepository.save(Workspace.builder().name("Deleted WS").profileId(profile.getId()).status(WorkspaceStatus.SOFT_DELETED).build());

        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces").header("Authorization", bearerFor(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].name").value("Active WS"));
    }

    @Test
    void getProfileWorkspaces_noAccess_returnsSameGenericErrorAsNonExistentProfile() throws Exception {
        User user = newUser("intruder_" + UUID.randomUUID());
        User owner = newUser("realowner_" + UUID.randomUUID());

        Profile realProfile = profileRepository.save(Profile.builder().name("Someone Else's").build());
        profileAccessRepository.save(ProfileAccess.builder().userId(owner.getId()).profileId(realProfile.getId()).role(ProfileRole.OWNER).build());

        // B4: existing profile the caller has no access to, and a random UUID that doesn't exist at all,
        // must return the exact same generic response (no enumeration oracle).
        var realProfileResult = mockMvc.perform(get("/api/v1/profiles/" + realProfile.getId() + "/workspaces").header("Authorization", bearerFor(user)))
                .andExpect(status().isNotFound())
                .andReturn();

        var randomUuidResult = mockMvc.perform(get("/api/v1/profiles/" + UUID.randomUUID() + "/workspaces").header("Authorization", bearerFor(user)))
                .andExpect(status().isNotFound())
                .andReturn();

        org.junit.jupiter.api.Assertions.assertEquals(
                realProfileResult.getResponse().getContentAsString(),
                randomUuidResult.getResponse().getContentAsString());
    }

    /**
     * F05-F8. Điều tra: {@code marketplaceOpen} (thêm vào {@code WorkspaceResponse} từ F02, đọc được
     * qua {@code GET /profiles/{id}/workspaces} trước cả khi F05 B1 tồn tại) có rò cho caller không
     * phải {@code WorkspaceMember} không, và nó có cùng yêu cầu quyền với B1
     * ({@code GET /workspaces/{id}/marketplace}, đòi {@code WorkspaceRole.MEMBER}) không.
     *
     * <p><b>Kết luận (không phải bug):</b> B3/B4 của {@code F02_PROFILE_WORKSPACE_CHECKLIST.md} đã
     * chốt tường minh từ trước — endpoint này là roster-level view ở tầng Profile, bất kỳ
     * {@code ProfileAccess} nào (kể cả role thấp nhất {@code CLIENT}) cũng thấy toàn bộ workspace
     * ACTIVE của Profile, cùng khuôn với {@code getProfileMembers}. {@code ProfileAccess} và
     * {@code WorkspaceMember} là 2 bảng độc lập (chỉ người tạo workspace tự động có
     * {@code WorkspaceMember}) nên 2 đường này KHÔNG cùng yêu cầu quyền — nhưng đó là chủ đích của
     * F02, không phải lỗ hổng phát sinh từ F05. Test này pin lại đúng hành vi đó, không phải bằng
     * chứng cho một lỗi cần vá.
     */
    @Test
    void getProfileWorkspaces_exposesMarketplaceOpenEvenWithoutWorkspaceMembership_byDesignPerF02B3B4() throws Exception {
        User client = newUser("f8_client_" + UUID.randomUUID());
        Profile profile = profileRepository.save(Profile.builder().name("F8Profile_" + UUID.randomUUID()).build());
        // Role thấp nhất ở tầng Profile — B4/getProfileMembers đã chốt "bất kỳ role nào cũng xem roster".
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(client.getId()).profileId(profile.getId()).role(ProfileRole.CLIENT).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("F8Workspace_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        // Cố ý KHÔNG thêm client vào WorkspaceMember của ws — đúng kịch bản "có ProfileAccess nhưng
        // chưa từng là thành viên của workspace con cụ thể này".
        org.junit.jupiter.api.Assertions.assertTrue(
                workspaceMemberRepository.findByUserIdAndWorkspaceId(client.getId(), ws.getId()).isEmpty(),
                "tiền đề của test: client KHÔNG phải WorkspaceMember của ws");

        // B1 (F05): đòi WorkspaceRole.MEMBER thật sự ⇒ 403.
        mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/marketplace").header("Authorization", bearerFor(client)))
                .andExpect(status().isForbidden());

        // Đường cũ F02 B3: chỉ đòi ProfileAccess (bất kỳ role) ⇒ 200, VÀ marketplaceOpen có mặt trong response.
        mockMvc.perform(get("/api/v1/profiles/" + profile.getId() + "/workspaces").header("Authorization", bearerFor(client)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(ws.getId()))
                .andExpect(jsonPath("$.data[0].marketplaceOpen").value(true));
    }
}
