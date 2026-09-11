package xyz.hustlytasker.portal;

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
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F09 E3 — tài liệu (ReviewVersion READY) + zip qua HTTP thật, FakeR2Storage làm kho R2 giả. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class PortalDocumentIntegrationTest {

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
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private JdbcTemplate jdbc;

    private static final String BASE = "/api/v1/portal/share/";

    /** Mỗi lời gọi một IP khác, không ngẫu nhiên — bốc trùng IP mà test rate limit đã đốt cạn là đỏ giả 429 (`OPEN_ITEMS` N37). */
    private static final java.util.concurrent.atomic.AtomicInteger NEXT_IP = new java.util.concurrent.atomic.AtomicInteger();

    private static String isolatedIp() {
        int n = NEXT_IP.incrementAndGet();
        return "203.0." + (113 + n / 250) + "." + (1 + n % 250);
    }

    private Integer newClient(String profileId) {
        return jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', now()) RETURNING id",
                Integer.class, "C_" + UUID.randomUUID(), profileId);
    }

    private String newLink(Integer clientId, String profileId, boolean allowDownload) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        shareLinkRepository.save(ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId).profileId(profileId)
                .allowDownload(allowDownload)
                .createdAt(LocalDateTime.now()).build());
        return raw;
    }

    private record Fixture(Profile profile, Workspace workspace, Integer client, String token) {
    }

    private Fixture newFixture() {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        String token = newLink(client, profile.getId(), true);
        return new Fixture(profile, ws, client, token);
    }

    private ReviewFolder newFolder(String workspaceId) {
        return folderRepository.save(ReviewFolder.builder()
                .workspaceId(workspaceId)
                .name("root")
                .path("/")
                .depth(0)
                .systemKey("root-" + UUID.randomUUID())
                .build());
    }

    /** Tạo asset + đúng 1 version READY, đã "up" nội dung giả lên FakeR2Storage. */
    private ReviewAsset newReadyAsset(String workspaceId, Integer clientId, String folderId,
                                       String fileName, byte[] content) {
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(folderId)
                .workspaceId(workspaceId)
                .clientId(String.valueOf(clientId))
                .name(fileName)
                .mediaKind(ReviewMediaKind.VIDEO)
                .createdById(UUID.randomUUID().toString())
                .build());

        String r2Key = "review/" + asset.getId() + "/v1";
        fakeR2Storage.putForTest(r2Key, content, "video/mp4");

        ReviewVersion version = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId())
                .versionNumber(1)
                .workspaceId(workspaceId)
                .fileName(fileName)
                .mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4")
                .sizeBytes((long) content.length)
                .pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW)
                .r2Key(r2Key)
                .uploadedAt(LocalDateTime.now())
                .readyAt(LocalDateTime.now())
                .uploaderId(UUID.randomUUID().toString())
                .build());

        assetRepository.setCurrentVersion(asset.getId(), version.getId());
        return assetRepository.findById(asset.getId()).orElseThrow();
    }

    @Test
    void listDocumentsReturnsOnlyReadyVersionsInScope() throws Exception {
        Fixture f = newFixture();
        ReviewFolder folder = newFolder(f.workspace().getId());
        newReadyAsset(f.workspace().getId(), f.client(), folder.getId(), "final-cut.mp4", "hello".getBytes());

        // Asset của client khác — không được xuất hiện.
        Integer otherClient = newClient(f.profile().getId());
        newReadyAsset(f.workspace().getId(), otherClient, folder.getId(), "foreign.mp4", "x".getBytes());

        mockMvc.perform(get(BASE + f.token() + "/documents").header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].fileName").value("final-cut.mp4"))
                .andExpect(jsonPath("$.data[0].currentVersion").value(true))
                // Không lộ khoá lưu trữ nội bộ.
                .andExpect(jsonPath("$.data[0].r2Key").doesNotExist());
    }

    @Test
    void allowDownloadFalseClosesListingLinksAndZipAlike() throws Exception {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        Integer client = newClient(profile.getId());
        String token = newLink(client, profile.getId(), false);
        ReviewFolder folder = newFolder(ws.getId());
        ReviewAsset asset = newReadyAsset(ws.getId(), client, folder.getId(), "a.mp4", "x".getBytes());

        mockMvc.perform(get(BASE + token + "/documents").header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));

        mockMvc.perform(get(BASE + token + "/documents/zip")
                        .param("assetIds", asset.getId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    @Test
    void downloadLinksSilentlyOmitVersionIdsOutsideScope() throws Exception {
        Fixture f = newFixture();
        ReviewFolder folder = newFolder(f.workspace().getId());
        ReviewAsset mine = newReadyAsset(f.workspace().getId(), f.client(), folder.getId(), "mine.mp4", "abc".getBytes());
        String myVersionId = mine.getCurrentVersionId();

        mockMvc.perform(get(BASE + f.token() + "/documents/download-links")
                        .param("versionIds", myVersionId, UUID.randomUUID().toString())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].versionId").value(myVersionId))
                .andExpect(jsonPath("$.data[0].url").isNotEmpty());
    }

    @Test
    void zipStreamsTheRequestedAssetsUncompressedAndByteIdentical() throws Exception {
        Fixture f = newFixture();
        ReviewFolder folder = newFolder(f.workspace().getId());
        byte[] contentA = "content of file A".getBytes();
        byte[] contentB = "content of file B, a bit longer".getBytes();
        ReviewAsset assetA = newReadyAsset(f.workspace().getId(), f.client(), folder.getId(), "a.mp4", contentA);
        ReviewAsset assetB = newReadyAsset(f.workspace().getId(), f.client(), folder.getId(), "b.mp4", contentB);

        byte[] zipBytes = mockMvc.perform(get(BASE + f.token() + "/documents/zip")
                        .param("assetIds", assetA.getId(), assetB.getId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        java.util.Map<String, byte[]> entries = new java.util.HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName(), zis.readAllBytes());
            }
        }

        assertEquals(2, entries.size());
        assertArrayEquals(contentA, entries.get("a.mp4"));
        assertArrayEquals(contentB, entries.get("b.mp4"));
    }

    @Test
    void zipWithNoValidAssetsReturnsTheUniform404() throws Exception {
        Fixture f = newFixture();

        mockMvc.perform(get(BASE + f.token() + "/documents/zip")
                        .param("assetIds", UUID.randomUUID().toString())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1171));
    }

    @Test
    void onlyTheCurrentVersionIsZippedEvenWhenShowAllVersionsIsTrueForListing() throws Exception {
        Fixture f = newFixture();
        // showAllVersions mặc định true (Builder.Default) trên newLink helper của test snapshot; ở đây
        // dùng lại token mặc định vì ClientShareLink.showAllVersions default = true.
        ReviewFolder folder = newFolder(f.workspace().getId());
        ReviewAsset asset = newReadyAsset(f.workspace().getId(), f.client(), folder.getId(), "v1.mp4", "old".getBytes());

        // Thêm version 2, READY, và trỏ currentVersionId sang nó — v1 vẫn còn nhưng không còn là hiện hành.
        ReviewVersion v2 = versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId())
                .versionNumber(2)
                .workspaceId(f.workspace().getId())
                .fileName("v2.mp4")
                .mediaKind(ReviewMediaKind.VIDEO)
                .mimeType("video/mp4")
                .sizeBytes(3L)
                .pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW)
                .r2Key("review/" + asset.getId() + "/v2")
                .uploadedAt(LocalDateTime.now())
                .readyAt(LocalDateTime.now())
                .uploaderId(UUID.randomUUID().toString())
                .build());
        fakeR2Storage.putForTest(v2.getR2Key(), "new content".getBytes(), "video/mp4");
        assetRepository.setCurrentVersion(asset.getId(), v2.getId());

        byte[] zipBytes = mockMvc.perform(get(BASE + f.token() + "/documents/zip")
                        .param("assetIds", asset.getId())
                        .header("X-Forwarded-For", isolatedIp()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        java.util.List<String> names = new java.util.ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                names.add(entry.getName());
            }
        }
        assertEquals(1, names.size());
        assertTrue(names.contains("v2.mp4"), "zip phải chứa bản HIỆN HÀNH (v2), không phải v1");
    }
}
