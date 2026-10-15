package xyz.hustlytasker.crm;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.BrandFolder;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.BrandFolderRepository;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Video review R1 (V07) against real Postgres: "New brand" from a brand folder's menu files the brand in THAT folder inside
 * the create ({@code brandFolderId} on {@code POST /crm/clients}) — folder A into A, folder B into B, the global button at the
 * root. Another agency's folder (or a made-up id) is 1412 and no brand is created; a campaign ignores the field and keeps
 * following its brand.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class ClientCreateInBrandFolderIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    JavaMailSender javaMailSender;

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired BrandFolderRepository brandFolderRepository;

    private record Fixture(Workspace workspace, Profile profile, User admin) {}

    @Test
    void aBrandMadeFromAFolderLandsInThatFolder_andTheGlobalButtonAtTheRoot() throws Exception {
        Fixture f = newFixture("bf_ok");
        BrandFolder a = newFolder(f, "Folder A");
        BrandFolder b = newFolder(f, "Folder B");

        Integer inA = createdId(create(f, "{\"name\":\"Brand in A\",\"brandFolderId\":\"" + a.getId() + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.brandFolderId").value(a.getId())));
        Integer inB = createdId(create(f, "{\"name\":\"Brand in B\",\"brandFolderId\":\"" + b.getId() + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.brandFolderId").value(b.getId())));
        Integer atRoot = createdId(create(f, "{\"name\":\"Brand at root\"}")
                .andExpect(status().isOk()));
        Integer blank = createdId(create(f, "{\"name\":\"Brand blank folder\",\"brandFolderId\":\"  \"}")
                .andExpect(status().isOk()));

        // What a reload reads: the stored row.
        assertEquals(a.getId(), clientRepository.findById(inA).orElseThrow().getBrandFolderId());
        assertEquals(b.getId(), clientRepository.findById(inB).orElseThrow().getBrandFolderId());
        assertNull(clientRepository.findById(atRoot).orElseThrow().getBrandFolderId());
        assertNull(clientRepository.findById(blank).orElseThrow().getBrandFolderId());
    }

    @Test
    void anotherAgencysFolderIsNotFound_andNoBrandIsLeftBehind() throws Exception {
        Fixture f = newFixture("bf_foreign");
        Fixture other = newFixture("bf_foreign_other");
        BrandFolder theirs = newFolder(other, "Their folder");

        create(f, "{\"name\":\"Probe brand\",\"brandFolderId\":\"" + theirs.getId() + "\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1412));
        create(f, "{\"name\":\"Probe brand 2\",\"brandFolderId\":\"" + UUID.randomUUID() + "\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1412));
        assertTrue(clientRepository.findAll().stream().noneMatch(c -> f.profile().getId().equals(c.getProfileId())),
                "the refused create wrote no brand");
    }

    @Test
    void aCampaignIgnoresTheFolderAndFollowsItsBrand() throws Exception {
        Fixture f = newFixture("bf_child");
        BrandFolder a = newFolder(f, "Folder A");
        Integer brand = createdId(create(f, "{\"name\":\"Parent brand\"}").andExpect(status().isOk()));

        Integer campaign = createdId(create(f, "{\"name\":\"Campaign\",\"parentId\":" + brand
                + ",\"brandFolderId\":\"" + a.getId() + "\"}").andExpect(status().isOk()));
        Client stored = clientRepository.findById(campaign).orElseThrow();
        assertEquals(brand, stored.getParentId());
        assertNull(stored.getBrandFolderId());
    }

    // ---------------------------------------------------------------------------------------------------------------

    private Fixture newFixture(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        String name = tag + "_admin_" + UUID.randomUUID().toString().substring(0, 8);
        User admin = userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(ws.getId()).role(WorkspaceRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder()
                .userId(admin.getId()).profileId(profile.getId()).role(ProfileRole.ADMIN).build());
        return new Fixture(ws, profile, admin);
    }

    private BrandFolder newFolder(Fixture f, String name) {
        return brandFolderRepository.save(BrandFolder.builder().profileId(f.profile().getId()).name(name).build());
    }

    private ResultActions create(Fixture f, String json) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + f.workspace().getId() + "/crm/clients").with(csrf())
                .header("Authorization", "Bearer " + jwtUtil.generateAccessToken(f.admin().getId(),
                        f.admin().getRole().name(), f.admin().getSessionVersion()))
                .contentType("application/json").content(json));
    }

    private static Integer createdId(ResultActions result) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.data.id");
    }
}
