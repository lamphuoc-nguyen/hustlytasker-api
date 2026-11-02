package xyz.hustlytasker.review;

import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.media.MuxPlaybackTokenIssuer;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.billing.config.BillingProperties;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F08 **B6** (`GET …/content`) và **E1-E4** (vé xem cho khách).
 *
 * <p>Hai thứ khác nhau nhưng cùng một luật nền: {@code showAllVersions} của link quyết định khách
 * thấy — và xin được vé cho — những bản nào. Test chung một file để nếu hai bên nói lệch nhau thì
 * lệch đó lộ ra ngay ở đây, chứ không phải ở một cái nút chết trên trang khách (board bày một bản mà
 * endpoint vé trả 404).
 *
 * <p>Mỗi test một IP riêng — cùng lý do đã ghi ở {@code GuestDecisionIntegrationTest}.
 */
class GuestShareContentIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private BillingProperties billingProperties;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private MuxPlaybackTokenIssuer tokenIssuer;

    private static final String BASE = "/api/v1/review/share/";

    private static String guestIp() {
        return "198.51.100." + (Math.abs(UUID.randomUUID().hashCode()) % 250 + 1);
    }

    // ---- fixtures ------------------------------------------------------------------------------

    private record Scene(Workspace workspace, User staff, ReviewAsset asset,
                         ReviewVersion head, ShareLink share) {
    }

    private Scene newScene(boolean showAllVersions, String rawPassword) {
        Profile profile = profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(true).build());
        String username = "u_" + UUID.randomUUID();
        User staff = userRepository.save(User.builder()
                .username(username).email(username + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        ReviewFolder folder = folderRepository.save(ReviewFolder.builder()
                .workspaceId(ws.getId()).name("root").path("/").depth(0)
                .systemKey("root:" + UUID.randomUUID()).build());
        ReviewAsset asset = assetRepository.save(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(ws.getId())
                .name("asset_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(staff.getId()).build());
        ReviewVersion head = newVersion(ws, asset, staff, 1, ReviewPipelineStatus.READY,
                ReviewState.AWAITING_REVIEW, "pb_" + UUID.randomUUID());
        asset.setCurrentVersionId(head.getId());
        asset = assetRepository.save(asset);

        ShareLink share = shareLinkRepository.save(ShareLink.builder()
                .slug("s-" + UUID.randomUUID()).workspaceId(ws.getId()).createdById(staff.getId())
                .allowComments(true).allowDownload(false).downloadOnlyWhenApproved(true)
                .showAllVersions(showAllVersions)
                .passwordHash(rawPassword == null ? null : passwordEncoder.encode(rawPassword))
                .build());
        shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), share.getId(), asset.getId());
        return new Scene(ws, staff, asset, head, share);
    }

    private ReviewVersion newVersion(Workspace ws, ReviewAsset asset, User uploader, int number,
                                     ReviewPipelineStatus pipeline, ReviewState state, String playbackId) {
        return versionRepository.save(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(number).workspaceId(ws.getId())
                .fileName("v" + number + ".mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(2048L).pipelineStatus(pipeline).reviewState(state)
                .muxPlaybackId(playbackId).muxAssetId("mux_" + UUID.randomUUID())
                .r2Key("r2/" + UUID.randomUUID())
                .readyAt(pipeline == ReviewPipelineStatus.READY ? LocalDateTime.now() : null)
                .uploaderId(uploader.getId()).build());
    }

    // ================================================================================ B6

    /**
     * AF A3 (N44 (4) chốt 2026-09-12: LOCKED khoá app nhân viên nhưng link /r/ VẪN chạy). Profile không có gói + cưỡng chế
     * đang bật ⇒ nhân viên bị 1271, còn khách qua slug vẫn 200 — guest không đi qua 4 guard nhân viên.
     */
    @Test
    void aGuestLinkKeepsWorkingWhileTheStudioIsLocked() throws Exception {
        String original = billingProperties.getEnforcementStart();
        billingProperties.setEnforcementStart("2000-01-01T00:00:00");
        try {
            Scene scene = newScene(false, null);
            mockMvc.perform(get(BASE + scene.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.assets.length()").value(1));
        } finally {
            billingProperties.setEnforcementStart(original);
        }
    }

    @Test
    void contentShowsOnlyTheHeadVersionWhenTheLinkDoesNotShowAllVersions() throws Exception {
        Scene scene = newScene(false, null);
        newVersion(scene.workspace(), scene.asset(), scene.staff(), 2,
                ReviewPipelineStatus.READY, ReviewState.AWAITING_REVIEW, "pb_other");

        mockMvc.perform(get(BASE + scene.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.showAllVersions").value(false))
                .andExpect(jsonPath("$.data.assets.length()").value(1))
                .andExpect(jsonPath("$.data.assets[0].id").value(scene.asset().getId()))
                .andExpect(jsonPath("$.data.assets[0].currentVersionId").value(scene.head().getId()))
                .andExpect(jsonPath("$.data.assets[0].versions.length()").value(1))
                .andExpect(jsonPath("$.data.assets[0].versions[0].id").value(scene.head().getId()));
    }

    @Test
    void contentShowsEveryVersionWhenTheLinkShowsAllVersions() throws Exception {
        Scene scene = newScene(true, null);
        newVersion(scene.workspace(), scene.asset(), scene.staff(), 2,
                ReviewPipelineStatus.READY, ReviewState.AWAITING_REVIEW, "pb_other");

        mockMvc.perform(get(BASE + scene.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assets[0].versions.length()").value(2))
                // Mới nhất trước — thứ tự board của khách.
                .andExpect(jsonPath("$.data.assets[0].versions[0].versionNumber").value(2));
    }

    /**
     * Không phải test "trường có đúng không" mà là test **rò rỉ**: response này đọc bởi internet ẩn
     * danh. Bốn trường dưới đây bị bỏ khỏi DTO một cách cố ý (xem javadoc {@code ShareContentResponse});
     * assert chúng vắng mặt là thứ duy nhất chặn một lần "tiện tay thêm field cho client dùng".
     */
    @Test
    void contentNeverLeaksInternalIdentifiers() throws Exception {
        Scene scene = newScene(false, null);

        mockMvc.perform(get(BASE + scene.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assets[0].versions[0].muxPlaybackId").doesNotExist())
                .andExpect(jsonPath("$.data.assets[0].versions[0].muxAssetId").doesNotExist())
                .andExpect(jsonPath("$.data.assets[0].versions[0].r2Key").doesNotExist())
                .andExpect(jsonPath("$.data.assets[0].versions[0].uploaderId").doesNotExist())
                .andExpect(jsonPath("$.data.assets[0].statusId").doesNotExist());
    }

    @Test
    void contentSaysEachVersionsFrameRateSoThePlayerCanStepByFrame() throws Exception {
        Scene scene = newScene(false, null);
        scene.head().setFpsNumerator(30000);
        scene.head().setFpsDenominator(1001);
        versionRepository.save(scene.head());

        mockMvc.perform(get(BASE + scene.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assets[0].versions[0].fpsNumerator").value(30000))
                .andExpect(jsonPath("$.data.assets[0].versions[0].fpsDenominator").value(1001));
    }

    @Test
    void contentCarriesNoCommentCount_thatTotalWouldCountInternalNotes() throws Exception {
        Scene scene = newScene(false, null);

        mockMvc.perform(get(BASE + scene.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assets[0].versions[0].commentCount").doesNotExist());
    }

    @Test
    void contentSaysWhetherEachVersionCanBeDownloaded_theServersWholeAnswer() throws Exception {
        Scene scene = newScene(false, null);
        String content = BASE + scene.share().getSlug() + "/content";

        mockMvc.perform(get(content).header("X-Forwarded-For", guestIp()))
                .andExpect(jsonPath("$.data.assets[0].versions[0].canDownload").value(false));

        scene.share().setAllowDownload(true);
        shareLinkRepository.save(scene.share());
        mockMvc.perform(get(content).header("X-Forwarded-For", guestIp()))
                .andExpect(jsonPath("$.data.assets[0].versions[0].canDownload").value(false));

        scene.head().setReviewState(ReviewState.APPROVED);
        versionRepository.save(scene.head());
        mockMvc.perform(get(content).header("X-Forwarded-For", guestIp()))
                .andExpect(jsonPath("$.data.assets[0].versions[0].canDownload").value(true));
    }

    @Test
    void contentHidesDraftVersions() throws Exception {
        Scene scene = newScene(true, null);
        newVersion(scene.workspace(), scene.asset(), scene.staff(), 2,
                ReviewPipelineStatus.UPLOADING, ReviewState.DRAFT, null);

        mockMvc.perform(get(BASE + scene.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assets[0].versions.length()").value(1))
                .andExpect(jsonPath("$.data.assets[0].versions[0].id").value(scene.head().getId()));
    }

    @Test
    void contentIsBehindThePasswordGate() throws Exception {
        Scene scene = newScene(false, "s3cret");

        mockMvc.perform(get(BASE + scene.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1161));
    }

    @Test
    void contentOnAnUnknownSlugIsUnavailable() throws Exception {
        mockMvc.perform(get(BASE + "nope-" + UUID.randomUUID() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1159));
    }

    // ================================================================================ E

    /** E1: cùng cái vé của F06, khác cánh cửa — và chữ ký phải verify được bằng public key thật. */
    @Test
    void aGuestGetsARealSignedPlaybackTicketWithNoIdentityAtAll() throws Exception {
        Scene scene = newScene(false, null);

        MvcResult result = mockMvc.perform(
                        post(BASE + scene.share().getSlug() + "/versions/" + scene.head().getId() + "/playback")
                                .with(csrf()).header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.data.thumbnailToken").isNotEmpty())
                .andReturn();

        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        String playbackId = scene.head().getMuxPlaybackId();
        assertEquals(playbackId, data.path("playbackId").asString());

        var claims = Jwts.parser().verifyWith(tokenIssuer.getPublicKey()).build()
                .parseSignedClaims(data.path("token").asString());
        assertEquals(playbackId, claims.getPayload().getSubject());
        assertTrue(claims.getPayload().getAudience().contains("v"));

        var thumbClaims = Jwts.parser().verifyWith(tokenIssuer.getPublicKey()).build()
                .parseSignedClaims(data.path("thumbnailToken").asString());
        assertTrue(thumbClaims.getPayload().getAudience().contains("t"),
                "vé thumbnail phải là aud=t — một vé v không mở được ảnh");
    }

    /**
     * E2 — luật của vé xem phải KHỚP luật của board (B6): link không bày bản cũ thì cũng không phát
     * vé cho bản cũ. Đây là cái test bắt được sự lệch nếu ai đó sửa một trong hai chỗ.
     */
    @Test
    void aGuestCannotGetATicketForAnOlderVersionWhenTheLinkHidesIt() throws Exception {
        Scene scene = newScene(false, null);
        ReviewVersion older = newVersion(scene.workspace(), scene.asset(), scene.staff(), 2,
                ReviewPipelineStatus.READY, ReviewState.AWAITING_REVIEW, "pb_old");

        mockMvc.perform(post(BASE + scene.share().getSlug() + "/versions/" + older.getId() + "/playback")
                        .with(csrf()).header("X-Forwarded-For", guestIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1164));
    }

    @Test
    void aGuestCanGetATicketForAnOlderVersionWhenTheLinkShowsAllVersions() throws Exception {
        Scene scene = newScene(true, null);
        ReviewVersion older = newVersion(scene.workspace(), scene.asset(), scene.staff(), 2,
                ReviewPipelineStatus.READY, ReviewState.AWAITING_REVIEW, "pb_old2");

        mockMvc.perform(post(BASE + scene.share().getSlug() + "/versions/" + older.getId() + "/playback")
                        .with(csrf()).header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.playbackId").value("pb_old2"));
    }

    /** E4: dùng LẠI 1152 của F06, không đẻ mã mới cho cùng một tình huống. */
    @Test
    void aVersionThatIsNotReadyYieldsTheSame1152AsTheStaffPath() throws Exception {
        Scene scene = newScene(true, null);
        ReviewVersion processing = newVersion(scene.workspace(), scene.asset(), scene.staff(), 2,
                ReviewPipelineStatus.PROCESSING, ReviewState.AWAITING_REVIEW, null);

        mockMvc.perform(post(BASE + scene.share().getSlug() + "/versions/" + processing.getId() + "/playback")
                        .with(csrf()).header("X-Forwarded-For", guestIp()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(1152));
    }

    @Test
    void aVersionOfAnotherShareYieldsNoTicket() throws Exception {
        Scene a = newScene(false, null);
        Scene b = newScene(false, null);

        mockMvc.perform(post(BASE + a.share().getSlug() + "/versions/" + b.head().getId() + "/playback")
                        .with(csrf()).header("X-Forwarded-For", guestIp()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1164));
    }

    /** Vé cũng nằm SAU cổng mật khẩu — nếu không, mật khẩu chỉ bảo vệ cái board, không bảo vệ video. */
    @Test
    void playbackIsBehindThePasswordGateToo() throws Exception {
        Scene scene = newScene(false, "s3cret");

        mockMvc.perform(post(BASE + scene.share().getSlug() + "/versions/" + scene.head().getId() + "/playback")
                        .with(csrf()).header("X-Forwarded-For", guestIp()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1161));
    }

    // ================================================================================ OC F1 (BG6)

    /**
     * OC F1 (BG6, Q-OC-20 = a): board {@code /r/} mang thương hiệu của agency sở hữu link — cùng các giá trị cổng khách
     * đã trả — cộng cờ {@code hideProductMark} cho FE. Trước mốc thu phí mọi agency đều được giấu dấu (D-OC-2).
     */
    @Test
    void contentCarriesTheAgencysBrandAndHidesTheProductMarkBeforeEnforcement() throws Exception {
        Scene scene = newScene(false, null);
        Profile profile = profileRepository.findById(scene.workspace().getProfileId()).orElseThrow();
        profile.setLogoUrl("https://cdn.example/fox.png");
        profile.setSettings(Map.of("portalAccent", "#112233", "portalShowAgencyBranding", false));
        profileRepository.save(profile);

        mockMvc.perform(get(BASE + scene.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.brand.agencyName").value(profile.getName()))
                .andExpect(jsonPath("$.data.brand.logoUrl").value("https://cdn.example/fox.png"))
                .andExpect(jsonPath("$.data.brand.accent").value("#112233"))
                .andExpect(jsonPath("$.data.brand.showAgencyBranding").value(false))
                .andExpect(jsonPath("$.data.brand.hideProductMark").value(true));
    }

    /** Sau mốc cưỡng chế, agency không có gói (LOCKED — link /r/ vẫn chạy, AF A3) hiện dấu sản phẩm. */
    @Test
    void onceEnforcedALinkOfAnAgencyWithoutAPlanShowsTheProductMark() throws Exception {
        String original = billingProperties.getEnforcementStart();
        billingProperties.setEnforcementStart("2000-01-01T00:00:00");
        try {
            Scene scene = newScene(false, null);
            mockMvc.perform(get(BASE + scene.share().getSlug() + "/content").header("X-Forwarded-For", guestIp()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.brand.hideProductMark").value(false));
        } finally {
            billingProperties.setEnforcementStart(original);
        }
    }

    /** D-OC-5 (canh): cổng — trước mật khẩu — không cho biết agency nào, cũng không lộ cờ white-label. */
    @Test
    void theGateRevealsNoBrandBeforeTheGuestIsThrough() throws Exception {
        Scene scene = newScene(false, "s3cret");
        mockMvc.perform(get(BASE + scene.share().getSlug() + "/gate").header("X-Forwarded-For", guestIp()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.brand").doesNotExist())
                .andExpect(jsonPath("$.data.agencyName").doesNotExist())
                .andExpect(jsonPath("$.data.hideProductMark").doesNotExist());
    }
}
