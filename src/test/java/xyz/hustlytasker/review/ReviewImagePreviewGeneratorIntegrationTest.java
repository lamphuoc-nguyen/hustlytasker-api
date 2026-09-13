package xyz.hustlytasker.review;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Limit;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.media.service.ImagePreviewOutcome;
import xyz.hustlytasker.media.service.MediaService;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.impl.ReviewImagePreviewGenerator;
import xyz.hustlytasker.review.service.impl.ReviewImagePreviewGenerator.Result;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AF C2 + C4 (OPEN_ITEMS N45 (2), Q-AF-4 = (a)) — {@link ReviewImagePreviewGenerator} trên Postgres thật + R2 giả.
 *
 * <p>{@link MediaService} bị mock CÓ CHỦ ĐÍCH (cùng lý do {@code ImageUploadEndpointIntegrationTest}): máy dev/CI không có
 * ImageMagick. Tham số dòng lệnh preview được ghim ở {@code ImageMagickMediaServiceTest}; ở đây ghim phần của module review —
 * stream đúng byte nguồn, ghi đúng key/kiểu, phân loại vĩnh viễn/tạm vào đúng cột, và không để object mồ côi.
 *
 * <p>Gọi {@link ReviewImagePreviewGenerator#generate} ĐỒNG BỘ — executor chỉ là cách chạy nó; test qua executor sẽ phải chờ.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class ReviewImagePreviewGeneratorIntegrationTest {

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

    private static final byte[] WEBP = "RIFF----WEBPVP8 preview".getBytes(StandardCharsets.US_ASCII);

    @MockitoBean private JavaMailSender javaMailSender;
    @MockitoBean private MediaService mediaService;

    @Autowired private ReviewImagePreviewGenerator generator;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private FakeR2Storage fakeR2Storage;

    // ---- fixtures ------------------------------------------------------------------------------

    private ReviewVersion image(long sizeBytes, byte[] content) {
        return version(ReviewMediaKind.IMAGE, "image/png", sizeBytes, content, ReviewPipelineStatus.READY, LocalDateTime.now());
    }

    private ReviewVersion version(ReviewMediaKind kind, String mime, long sizeBytes, byte[] content,
                                  ReviewPipelineStatus status, LocalDateTime readyAt) {
        String suffix = UUID.randomUUID().toString();
        User owner = userRepository.save(User.builder()
                .username("pv_" + suffix).email("pv_" + suffix + "@example.com").role(UserRole.USER).sessionVersion(0).build());
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + suffix).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("WS_" + suffix).profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).marketplaceOpen(false).build());
        ReviewFolder folder = folderRepository.saveAndFlush(ReviewFolder.builder()
                .workspaceId(workspace.getId()).name("F_" + suffix).path("/F_" + suffix).depth(0).createdById(owner.getId()).build());
        ReviewAsset asset = assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(workspace.getId()).name("A_" + suffix).mediaKind(kind)
                .createdById(owner.getId()).build());
        String r2Key = "reviews/" + workspace.getId() + "/" + asset.getId() + "/" + suffix + "/final/shot";
        fakeR2Storage.putForTest(r2Key, content, mime);
        return versionRepository.saveAndFlush(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(1).workspaceId(workspace.getId())
                .fileName("shot").mediaKind(kind).mimeType(mime).sizeBytes(sizeBytes)
                .pipelineStatus(status).reviewState(ReviewState.AWAITING_REVIEW).readyAt(readyAt)
                .uploaderId(owner.getId()).r2Key(r2Key).build());
    }

    private ReviewVersion reload(ReviewVersion version) {
        return versionRepository.findById(version.getId()).orElseThrow();
    }

    private void renderReturns(ImagePreviewOutcome outcome) {
        when(mediaService.renderPreview(any(), any(), anyInt())).thenAnswer(invocation -> {
            if (outcome == ImagePreviewOutcome.RENDERED) {
                Files.write(invocation.getArgument(1, Path.class), WEBP);
            }
            return outcome;
        });
    }

    // ---- C2 -------------------------------------------------------------------------------------

    @Test
    void anImageGetsAWebpPreviewRenderedFromItsOriginalBytes() throws Exception {
        byte[] original = "PNG original bytes of the master".getBytes(StandardCharsets.ISO_8859_1);
        ReviewVersion image = image(original.length, original);
        AtomicReference<byte[]> seenSource = new AtomicReference<>();
        when(mediaService.renderPreview(any(), any(), anyInt())).thenAnswer(invocation -> {
            seenSource.set(Files.readAllBytes(invocation.getArgument(0, Path.class)));
            Files.write(invocation.getArgument(1, Path.class), WEBP);
            return ImagePreviewOutcome.RENDERED;
        });

        assertEquals(Result.READY, generator.generate(image.getId()));

        String expectedKey = "reviews/" + image.getWorkspaceId() + "/previews/" + image.getId() + ".webp";
        ReviewVersion after = reload(image);
        assertEquals(expectedKey, after.getPreviewKey(), "key theo versionId — bản copy H6 dùng chung r2Key nên không suy từ r2Key");
        assertNull(after.getPreviewFailedAt());
        assertArrayEquals(original, seenSource.get(), "ImageMagick phải nhận đúng byte bản gốc trên R2");
        verify(mediaService).renderPreview(any(), any(), eq(1600));
        assertTrue(fakeR2Storage.exists(expectedKey));
        assertEquals("image/webp", fakeR2Storage.contentTypeOf(expectedKey));
        assertArrayEquals(WEBP, fakeR2Storage.readHead(expectedKey, 1024));

        clearInvocations(mediaService);
        assertEquals(Result.SKIPPED, generator.generate(image.getId()), "đã có kết luận ⇒ không render lại");
        verify(mediaService, never()).renderPreview(any(), any(), anyInt());
    }

    /** Q-AF-4: nguồn quá trần (100 MB, số hệ cũ) ⇒ kết luận vĩnh viễn, khách nhận 1342 — không tải nổi byte nào về VPS. */
    @Test
    void aSourceOverTheByteCapIsMarkedUnavailableWithoutEverBeingDownloaded() {
        ReviewVersion huge = image(100L * 1024 * 1024 + 1, new byte[8]);

        assertEquals(Result.UNAVAILABLE, generator.generate(huge.getId()));

        assertNotNull(reload(huge).getPreviewFailedAt());
        assertNull(reload(huge).getPreviewKey());
        verify(mediaService, never()).renderPreview(any(), any(), anyInt());
    }

    @Test
    void imageMagickVerdictsSplitIntoPermanentAndRetryLater() {
        ReviewVersion bomb = image(64, new byte[64]);
        renderReturns(ImagePreviewOutcome.TOO_LARGE);
        assertEquals(Result.UNAVAILABLE, generator.generate(bomb.getId()));
        assertNotNull(reload(bomb).getPreviewFailedAt());

        ReviewVersion corrupt = image(64, new byte[64]);
        renderReturns(ImagePreviewOutcome.UNPROCESSABLE);
        assertEquals(Result.UNAVAILABLE, generator.generate(corrupt.getId()));
        assertNotNull(reload(corrupt).getPreviewFailedAt());

        for (ImagePreviewOutcome transientOutcome : List.of(ImagePreviewOutcome.BUSY, ImagePreviewOutcome.TOOL_UNAVAILABLE)) {
            ReviewVersion later = image(64, new byte[64]);
            renderReturns(transientOutcome);
            assertEquals(Result.RETRY_LATER, generator.generate(later.getId()), transientOutcome.name());
            ReviewVersion after = reload(later);
            assertNull(after.getPreviewKey(), transientOutcome + " không được ghi preview");
            assertNull(after.getPreviewFailedAt(), transientOutcome + " là lỗi TẠM — không được kết luận 'không xem trước được'");
            assertFalse(fakeR2Storage.exists("reviews/" + later.getWorkspaceId() + "/previews/" + later.getId() + ".webp"));
        }
    }

    @Test
    void onlyLiveReadyImagesWithoutAVerdictAreEverRendered() {
        renderReturns(ImagePreviewOutcome.RENDERED);
        ReviewVersion video = version(ReviewMediaKind.VIDEO, "video/mp4", 64, new byte[64], ReviewPipelineStatus.READY, LocalDateTime.now());
        ReviewVersion uploading = version(ReviewMediaKind.IMAGE, "image/png", 64, new byte[64], ReviewPipelineStatus.UPLOADING, null);
        ReviewVersion trashed = image(64, new byte[64]);
        trashed.setDeletedAt(LocalDateTime.now());
        versionRepository.saveAndFlush(trashed);

        for (ReviewVersion v : List.of(video, uploading, trashed)) {
            assertEquals(Result.SKIPPED, generator.generate(v.getId()), v.getMediaKind() + "/" + v.getPipelineStatus());
        }
        assertEquals(Result.SKIPPED, generator.generate(UUID.randomUUID().toString()));
        verify(mediaService, never()).renderPreview(any(), any(), anyInt());
    }

    /** Purge thắng giữa lúc render: hàng đã mất ⇒ object preview vừa ghi không ai trỏ tới ⇒ phải xoá, không để tính tiền. */
    @Test
    void aVersionPurgedWhileRenderingLeavesNoOrphanPreviewObject() {
        ReviewVersion image = image(64, new byte[64]);
        when(mediaService.renderPreview(any(), any(), anyInt())).thenAnswer(invocation -> {
            Files.write(invocation.getArgument(1, Path.class), WEBP);
            versionRepository.deleteById(image.getId());
            return ImagePreviewOutcome.RENDERED;
        });

        assertEquals(Result.SKIPPED, generator.generate(image.getId()));

        assertFalse(versionRepository.findById(image.getId()).isPresent());
        assertFalse(fakeR2Storage.exists("reviews/" + image.getWorkspaceId() + "/previews/" + image.getId() + ".webp"));
    }

    // ---- C4 -------------------------------------------------------------------------------------

    /**
     * Ứng viên janitor: ảnh READY còn sống chưa kết luận, đủ tuổi (hoặc không có mốc — dữ liệu import). Không: vừa READY (lượt
     * nộp lúc complete có thể đang chạy), đã có kết luận, video, trong thùng rác, chưa READY.
     */
    @Test
    void theJanitorCandidatesAreExactlyOldLiveReadyImagesWithoutAVerdict() {
        LocalDateTime now = LocalDateTime.now();
        ReviewVersion old = version(ReviewMediaKind.IMAGE, "image/png", 64, new byte[64], ReviewPipelineStatus.READY, now.minusHours(1));
        ReviewVersion imported = version(ReviewMediaKind.IMAGE, "image/png", 64, new byte[64], ReviewPipelineStatus.READY, null);
        ReviewVersion fresh = version(ReviewMediaKind.IMAGE, "image/png", 64, new byte[64], ReviewPipelineStatus.READY, now);
        ReviewVersion failed = version(ReviewMediaKind.IMAGE, "image/png", 64, new byte[64], ReviewPipelineStatus.READY, now.minusHours(1));
        failed.setPreviewFailedAt(now.minusMinutes(30));
        versionRepository.saveAndFlush(failed);
        ReviewVersion done = version(ReviewMediaKind.IMAGE, "image/png", 64, new byte[64], ReviewPipelineStatus.READY, now.minusHours(1));
        done.setPreviewKey("reviews/x/previews/" + done.getId() + ".webp");
        versionRepository.saveAndFlush(done);
        ReviewVersion video = version(ReviewMediaKind.VIDEO, "video/mp4", 64, new byte[64], ReviewPipelineStatus.READY, now.minusHours(1));
        ReviewVersion trashed = version(ReviewMediaKind.IMAGE, "image/png", 64, new byte[64], ReviewPipelineStatus.READY, now.minusHours(1));
        trashed.setDeletedAt(now.minusMinutes(10));
        versionRepository.saveAndFlush(trashed);
        ReviewVersion processing = version(ReviewMediaKind.IMAGE, "image/png", 64, new byte[64], ReviewPipelineStatus.UPLOADED, null);

        List<String> candidates = versionRepository.findPreviewCandidateIds(ReviewMediaKind.IMAGE, ReviewPipelineStatus.READY,
                now.minusMinutes(5), Limit.of(10_000));

        assertTrue(candidates.contains(old.getId()));
        assertTrue(candidates.contains(imported.getId()), "dữ liệu import không có readyAt vẫn phải được nhặt");
        for (ReviewVersion excluded : List.of(fresh, failed, done, video, trashed, processing)) {
            assertFalse(candidates.contains(excluded.getId()),
                    excluded.getMediaKind() + "/" + excluded.getPipelineStatus() + " không phải ứng viên");
        }
    }
}
