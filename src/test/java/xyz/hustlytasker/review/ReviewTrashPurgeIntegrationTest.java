package xyz.hustlytasker.review;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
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
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.GuestSubscription;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.entity.ShareLinkItem;
import xyz.hustlytasker.review.media.FakeMuxService;
import xyz.hustlytasker.review.repository.GuestSessionRepository;
import xyz.hustlytasker.review.repository.GuestSubscriptionRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.scheduler.ReviewTrashPurgeJanitor;
import xyz.hustlytasker.review.service.ReviewTrashPurgeService;
import xyz.hustlytasker.review.service.ReviewTrashPurgeService.PurgeMode;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.review.service.ReviewTrashPurgeService.PurgeReport;
import xyz.hustlytasker.review.service.impl.ReviewTrashPurgeWorker;
import xyz.hustlytasker.review.storage.FakeR2Storage;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;

/**
 * F16 D9 — {@code purgeExpiredTrash}, thứ phá huỷ nhất của feature này.
 *
 * <h2>Ba câu hỏi test này phải trả lời, theo đúng thứ tự rủi ro</h2>
 * <ol>
 *   <li><b>D9.4 — "dry-run" có thật là dry-run không?</b> Cho tới khi có test, đó mới chỉ là một lời
 *       khẳng định. {@link #theDryRunTouchesNothingInAnyOfTheThreeSystems()} kiểm cả ba hệ thống, không
 *       chỉ DB — vì cái đắt nhất khi bật nhầm nằm ở Mux và R2, nơi không có rollback nào.</li>
 *   <li><b>D9.2 — cascade huỷ đúng những gì?</b> Việc chấp nhận mất bình luận của khách là điều kiện
 *       CÓ ĐIỀU KIỆN: chấp nhận, <i>miễn là</i> phạm vi được ghim bằng test. Đó là
 *       {@link #executingThePurgeDestroysTheCommentThreadButSparesTheAssetsOwnDependents()}.</li>
 *   <li><b>D9.3 — head-guard có thật sự chặn không?</b> Không có nó, lệnh xoá <b>thành công</b> và âm
 *       thầm để {@code currentVersionId = NULL} ({@code ON DELETE SET NULL}), nên không có lỗi nào để
 *       mà phát hiện.</li>
 * </ol>
 *
 * <h2>⚠️ Một đính chính so với kế hoạch Giai đoạn E</h2>
 * Kế hoạch viết "chứng minh {@code ReviewComment}, {@code ShareLinkItem} và {@code GuestSubscription}
 * đều biến mất cùng một {@code ReviewAsset} bị purge". Với D9.3 (purge theo VERSION) điều đó
 * <b>không đúng</b>, và sự khác biệt là có thật chứ không phải chi tiết: {@code ReviewComment} treo vào
 * {@code versionId} nên nó chết cùng version, còn {@code ShareLinkItem}/{@code GuestSubscription} treo
 * vào {@code assetId} — mà asset thì D9.3 GIỮ LẠI. Test dưới đây ghim cả hai nửa, vì "cái gì sống sót"
 * là một nửa của phạm vi cascade, không phải phần thừa. Xem F16-3 trong {@code HISTORY_CODE_REVIEWS.md}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class ReviewTrashPurgeIntegrationTest {

    /** Khớp {@code app.review.purge.trash-retention-days} mặc định (class diagram vẽ "30 ngày"). */
    private static final int TRASH_RETENTION_DAYS = 30;

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 2, 20, 0);
    private static final LocalDateTime LONG_AGO = NOW.minusDays(TRASH_RETENTION_DAYS + 1);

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

    @MockitoBean private JavaMailSender javaMailSender;
    @MockitoBean private Clock clock;

    @Autowired private ReviewTrashPurgeService purgeService;
    @Autowired private ReviewTrashPurgeJanitor janitor;
    @Autowired private ReviewTrashPurgeWorker worker;
    @Autowired private ReviewVersionRepository versionRepository;
    @Autowired private ReviewAssetRepository assetRepository;
    @Autowired private ReviewFolderRepository folderRepository;
    @Autowired private ReviewCommentRepository commentRepository;
    @Autowired private ShareLinkRepository shareLinkRepository;
    @Autowired private ShareLinkItemRepository shareLinkItemRepository;
    @Autowired private GuestSessionRepository guestSessionRepository;
    @Autowired private GuestSubscriptionRepository guestSubscriptionRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private FakeMuxService fakeMuxService;
    @Autowired private FakeR2Storage fakeR2Storage;
    @Autowired private PlanSubscriptionRepository subscriptionRepository;
    @Autowired private PlanSubscriptionMemberRepository subscriptionMemberRepository;
    @Autowired private EntityManager em;

    /**
     * Dọn sạch ứng viên purge của mọi test TRƯẮC — và đó không phải thói quen vệ sinh, nó là điều kiện
     * để các assert dưới đây có nghĩa. Purge quét TOÀN hệ thống (không có workspace nào để scope theo —
     * xem {@code @CrossWorkspaceQuery} trên {@code findPurgeCandidates}), nên một version quá hạn do test
     * trước để lại sẽ được đếm vào {@code candidates()}/{@code deleted()} của test sau. Chạy một lượt
     * {@code EXECUTE} ở đây cho phép kiểm con số CHÍNH XÁC thay vì phải hạ xuống {@code >= 1} — và con số
     * chính xác mới là thứ phát hiện được "sweep xoá nhiều hơn nó nên xoá".
     */
    @BeforeEach
    void setUp() {
        freezeAt(NOW);
        purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);
    }

    // ================================================================ D9.4 — dry-run là dry-run thật

    /**
     * Nếu chỉ giữ được MỘT test của F16, giữ cái này.
     *
     * <p>"Dry-run" là toàn bộ thứ đứng giữa sweep này và một thao tác xoá không hoàn tác được trên ba
     * hệ thống. Không có test, nó là một lời khẳng định. Và nó phải kiểm cả Mux lẫn R2, không chỉ DB:
     * hai cái đó nằm ngoài tầm rollback của mọi transaction, nên một lỗi ở đó là lỗi vĩnh viễn.
     */
    @Test
    void theDryRunTouchesNothingInAnyOfTheThreeSystems() {
        Fixture f = newPurgeableVersion();

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.DRY_RUN);

        assertEquals(0, report.deleted(), "dry-run không được xoá dòng nào");
        assertEquals(0, report.externalCleanupFailures(), "dry-run không gọi ra ngoài thì không thể hỏng");
        assertTrue(versionRepository.findById(f.versionId()).isPresent(), "hàng version phải còn nguyên");
        assertTrue(commentRepository.findById(f.commentId()).isPresent(), "bình luận phải còn nguyên");
        assertTrue(fakeMuxService.hasAsset(f.muxAssetId()), "asset trên Mux phải còn nguyên");
        assertTrue(fakeR2Storage.exists(f.r2Key()), "object bản gốc trên R2 phải còn nguyên");
        assertTrue(fakeR2Storage.exists(f.thumbnailKey()), "thumbnail trên R2 phải còn nguyên");
    }

    /**
     * Đường CHẠY THẬT trong production là scheduler, không phải service — nên bất biến dry-run phải
     * được ghim ở đúng cửa đó. {@code ReviewTrashPurgeJanitor} truyền cứng {@code DRY_RUN}; nếu ai đó
     * đổi hằng ấy thành {@code EXECUTE}, test này là thứ đỏ lên.
     */
    @Test
    void theScheduledEntryPointItselfDeletesNothing() {
        Fixture f = newPurgeableVersion();

        janitor.purgeExpiredTrash();

        assertTrue(versionRepository.findById(f.versionId()).isPresent(),
                "cron chạy ở chế độ DRY_RUN — đổi hằng đó là quyết định của OPEN_ITEMS H16, không phải của cron");
        assertTrue(fakeMuxService.hasAsset(f.muxAssetId()));
    }

    // ================================================================ D9.2 — phạm vi cascade, ghim lại

    /**
     * D9.2 chấp nhận mất bình luận của khách <b>với điều kiện</b> phạm vi được ghim. Đây là chỗ ghim.
     *
     * <p>Gọi thẳng {@link PurgeMode#EXECUTE} — đúng như kế hoạch Giai đoạn E yêu cầu: sweep chạy dry-run
     * nên đi qua cửa scheduler thì test sẽ không khẳng định được gì cả.
     *
     * <p>Hai nửa, và nửa thứ hai mới là nửa dễ đọc sai: {@code ReviewComment} treo vào
     * {@code versionId} nên nó chết cùng version; {@code ShareLinkItem} và {@code GuestSubscription}
     * treo vào {@code assetId}, mà D9.3 GIỮ asset lại — nên chúng SỐNG. Đó là hệ quả trực tiếp của việc
     * chọn purge theo version, và là lý do một purge cấp asset sẽ có phạm vi rộng hơn hẳn.
     */
    @Test
    void executingThePurgeDestroysTheCommentThreadButSparesTheAssetsOwnDependents() {
        Fixture f = newPurgeableVersion();
        String shareLinkItemId = f.shareLinkItemId();
        String guestSubscriptionId = f.guestSubscriptionId();

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertEquals(1, report.deleted());
        assertFalse(versionRepository.findById(f.versionId()).isPresent(), "version bị xoá cứng");
        assertFalse(commentRepository.findById(f.commentId()).isPresent(),
                "ReviewComment_versionId_fkey là CASCADE — bình luận (kể cả của KHÁCH) mất theo version");

        // Nửa còn lại của phạm vi: những gì SỐNG SÓT vì purge chạy theo version chứ không theo asset.
        assertTrue(assetRepository.findById(f.assetId()).isPresent(), "asset ở lại (D9.3)");
        assertTrue(shareLinkItemRepository.findById(shareLinkItemId).isPresent(),
                "ShareLinkItem treo vào assetId, mà asset còn sống — nên nó KHÔNG bị cuốn theo");
        assertTrue(guestSubscriptionRepository.findById(guestSubscriptionId).isPresent(),
                "GuestSubscription cũng treo vào assetId — cùng lý do");
    }

    /** Con số D9.2 yêu cầu phải hiện ra mỗi lượt: mất mát được CHẤP NHẬN, nên không được giấu. */
    @Test
    void theDryRunReportsHowManyCommentsItWouldDestroy() {
        newPurgeableVersion();

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.DRY_RUN);

        assertEquals(1, report.candidates());
        assertTrue(report.commentsAtRisk() >= 1,
                "dry-run phải nói ra số bình luận sẽ mất — đó là điều kiện D9.2 chấp nhận mất mát");
    }

    // ================================================================ D9.3 — head-guard và cửa sổ hạn

    /**
     * Lỗ hổng của thiết kế cũ, vá ở đây.
     *
     * <p>{@code ReviewAsset_currentVersionId_fkey} là {@code ON DELETE SET NULL}: không có guard thì
     * lệnh xoá <b>thành công</b> và con trỏ head của asset âm thầm thành null. Không exception, không
     * dòng log, không cách nào biết trừ khi có ai đó mở asset ra xem.
     */
    @Test
    void aVersionStillActingAsItsAssetsHeadIsNeverAPurgeCandidate() {
        Fixture f = newPurgeableVersion();
        assetRepository.setCurrentVersion(f.assetId(), f.versionId());
        em.clear();

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertEquals(0, report.deleted(), "quá hạn nhưng vẫn là head — không được xoá");
        assertTrue(versionRepository.findById(f.versionId()).isPresent());
        assertEquals(f.versionId(), assetRepository.findById(f.assetId()).orElseThrow().getCurrentVersionId(),
                "con trỏ head phải nguyên vẹn — đây chính là thứ SET NULL sẽ âm thầm xoá");
        assertTrue(report.heldByHeadGuard() >= 1,
                "guard phải BÁO CÁO số lần nó chặn, nếu không nó là một vị ngữ im lặng");
    }

    @Test
    void aVersionInsideTheRetentionWindowIsNotACandidate() {
        // Biên: xoá mềm hôm qua, cửa sổ 30 ngày. Một lỗi off-by-one ở đây xoá dữ liệu thật của người
        // dùng còn đang trong thời hạn khôi phục, và không sinh ra lỗi nào để ai đó nhận ra.
        Fixture f = newPurgeableVersion(NOW.minusDays(1));

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertEquals(0, report.candidates(), "mới xoá mềm 1 ngày — vẫn trong thùng rác");
        assertTrue(versionRepository.findById(f.versionId()).isPresent());
    }

    @Test
    void aVersionThatWasNeverSoftDeletedIsNotACandidate() {
        Fixture f = newPurgeableVersion(null);

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertEquals(0, report.candidates(), "chưa vào thùng rác thì không thể bị dọn khỏi thùng rác");
        assertTrue(versionRepository.findById(f.versionId()).isPresent());
    }

    // ================================================================ H18 — đo lỗ hổng thay vì vá nó

    /**
     * {@code ReviewAsset.deletedAt}/{@code ReviewFolder.deletedAt} không sweep nào đọc, vì purge chạy
     * theo version. Đó là lỗ hổng của thiết kế CŨ, kế thừa có ý thức (D9.3) — F16 <b>đo</b> nó thay vì
     * <b>vá</b> nó, vì vá là build một sweep cấp asset mà không diagram nào vẽ.
     *
     * <p>Test này là thứ biến "H18 sẽ tự có số" từ một dự định thành một sự thật kiểm chứng được.
     */
    @Test
    void theDryRunCountsTheSoftDeletedAssetsAndFoldersThatNoSweepWillEverReach() {
        Fixture f = newPurgeableVersion();
        ReviewAsset orphanAsset = assetRepository.findById(f.assetId()).orElseThrow();
        orphanAsset.setDeletedAt(LONG_AGO);
        assetRepository.saveAndFlush(orphanAsset);
        ReviewFolder orphanFolder = folderRepository.findById(f.folderId()).orElseThrow();
        orphanFolder.setDeletedAt(LONG_AGO);
        folderRepository.saveAndFlush(orphanFolder);
        em.clear();

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.DRY_RUN);

        assertTrue(report.softDeletedAssetsPastWindow() >= 1, "H18 phải trở thành một CON SỐ trong log");
        assertTrue(report.softDeletedFoldersPastWindow() >= 1, "cả folder cũng vậy");
        // Và chúng vẫn còn đó: F16 đếm, F16 không dọn.
        assertTrue(assetRepository.findById(f.assetId()).isPresent());
        assertTrue(folderRepository.findById(f.folderId()).isPresent());
    }

    // ================================================================ D2 — idempotent, nên không cần lock

    @Test
    void executingThePurgeTwiceIsANoOpTheSecondTime() {
        Fixture f = newPurgeableVersion();

        PurgeReport first = purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);
        PurgeReport second = purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertEquals(1, first.deleted());
        assertEquals(0, second.deleted(), "lượt hai không còn ứng viên nào — idempotent theo cấu tạo (D2)");
        assertEquals(0, second.candidates());
        assertFalse(versionRepository.findById(f.versionId()).isPresent());
    }

    @Test
    void executingThePurgeAlsoCleansUpMuxAndR2AfterTheRowIsCommitted() {
        // D9.1: dọn media SAU commit. Chiều hỏng đã chọn là "media mồ côi", không phải "hàng trỏ tới
        // media đã mất" — nhưng đường thành công vẫn phải dọn sạch cả ba, nếu không thì cái giá của
        // việc bật H16 sẽ là một hoá đơn Mux/R2 không bao giờ giảm.
        Fixture f = newPurgeableVersion();

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertEquals(0, report.externalCleanupFailures());
        assertFalse(fakeMuxService.hasAsset(f.muxAssetId()), "asset Mux phải được xoá");
        assertFalse(fakeR2Storage.exists(f.r2Key()), "bản gốc R2 phải được xoá");
        assertFalse(fakeR2Storage.exists(f.thumbnailKey()), "thumbnail R2 phải được xoá");
        assertFalse(assetRepository.findById(f.assetId()).orElseThrow().getOrphanedFromPurge(),
                "dọn sạch thì KHÔNG được đánh orphanedFromPurge — cờ đó chỉ dành cho lúc hỏng");
    }

    // ================================================================ RV H1 — media dùng chung (RV-10)

    /**
     * Bản copy (RV H6) dùng chung object R2 và playback Mux với nguồn. Purge bản gốc mà xoá media thì bản copy còn
     * sống thành "hàng trỏ tới media đã mất" — đúng chiều hỏng D9.1 cấm, và hệ cũ làm y như vậy.
     */
    @Test
    void purgingTheOriginalWhileACopyStillSharesItsMediaKeepsTheMediaAndHandsTheMuxAssetToTheCopy() {
        Fixture f = newPurgeableVersion();
        String copyVersionId = newSharedCopy(f, null);

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertEquals(1, report.deleted());
        assertEquals(1, report.sharedR2Kept());
        assertEquals(1, report.sharedMuxKept());
        assertFalse(versionRepository.findById(f.versionId()).isPresent(), "bản gốc vẫn bị xoá cứng");
        assertTrue(fakeR2Storage.exists(f.r2Key()), "object R2 còn bản copy dùng — không được xoá");
        assertTrue(fakeR2Storage.exists(f.thumbnailKey()), "thumbnail còn bản copy dùng — không được xoá");
        assertTrue(fakeMuxService.hasAsset(f.muxAssetId()), "Mux asset còn bản copy phát — không được xoá");
        assertEquals(f.muxAssetId(), versionRepository.findById(copyVersionId).orElseThrow().getMuxAssetId(),
                "bản copy phải nhận muxAssetId — webhook Mux khớp version theo cột này");
        assertFalse(assetRepository.findById(f.assetId()).orElseThrow().getOrphanedFromPurge(),
                "giữ media dùng chung là đường đúng, không phải dọn hỏng");
    }

    /** Tham chiếu cuối đi thì media đi theo — dù hàng nào đang giữ {@code muxAssetId} lúc đó. */
    @Test
    void purgingTheLastReferenceToSharedMediaDeletesIt() {
        Fixture f = newPurgeableVersion();
        newSharedCopy(f, LONG_AGO);

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertEquals(2, report.deleted());
        assertEquals(1, report.sharedR2Kept(), "hàng xoá trước giữ media, hàng xoá sau là tham chiếu cuối");
        assertEquals(0, report.externalCleanupFailures());
        assertFalse(fakeR2Storage.exists(f.r2Key()), "không còn ai dùng — object R2 phải được xoá");
        assertFalse(fakeR2Storage.exists(f.thumbnailKey()), "thumbnail cũng vậy");
        assertFalse(fakeMuxService.hasAsset(f.muxAssetId()), "Mux asset cũng vậy");
    }

    /**
     * AF C2 — preview ảnh ({@code previewKey}) dùng chung với bản copy H6 như thumbnail: purge bản gốc giữ object, tham chiếu cuối
     * đi thì object đi theo. Thiếu đếm tham chiếu thì khách của bản copy nhận URL tới object đã mất; thiếu xoá thì preview mồ côi
     * tính tiền mãi.
     */
    @Test
    void aPreviewSharedWithACopyIsKeptUntilItsLastReferenceIsPurged() {
        Fixture f = newPurgeableVersion();
        String previewKey = "reviews/" + f.workspaceId() + "/previews/" + f.versionId() + ".webp";
        fakeR2Storage.putForTest(previewKey, "webp-bytes", "image/webp");
        ReviewVersion original = versionRepository.findById(f.versionId()).orElseThrow();
        original.setPreviewKey(previewKey);
        versionRepository.saveAndFlush(original);
        String copyVersionId = newSharedCopy(f, null);
        ReviewVersion copy = versionRepository.findById(copyVersionId).orElseThrow();
        copy.setPreviewKey(previewKey);
        versionRepository.saveAndFlush(copy);
        em.clear();

        purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertFalse(versionRepository.findById(f.versionId()).isPresent());
        assertTrue(fakeR2Storage.exists(previewKey), "preview còn bản copy dùng — không được xoá");

        copy = versionRepository.findById(copyVersionId).orElseThrow();
        copy.setDeletedAt(LONG_AGO);
        versionRepository.saveAndFlush(copy);
        em.clear();

        purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertFalse(versionRepository.findById(copyVersionId).isPresent());
        assertFalse(fakeR2Storage.exists(previewKey), "tham chiếu cuối đi ⇒ preview phải được xoá");
    }

    @Test
    void theDryRunReportsSharedMediaItWouldKeepAndTouchesNothing() {
        Fixture f = newPurgeableVersion();
        String copyVersionId = newSharedCopy(f, null);

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.DRY_RUN);

        assertEquals(1, report.sharedR2Kept());
        assertEquals(1, report.sharedMuxKept());
        assertEquals(0, report.skippedRaced());
        assertTrue(versionRepository.findById(f.versionId()).isPresent());
        assertNull(versionRepository.findById(copyVersionId).orElseThrow().getMuxAssetId(),
                "dry-run không được chuyển muxAssetId");
    }

    // ================================================================ RV H1 — kiểm lại dưới khoá (RV-26)

    /**
     * Lượt quét chạy NGOÀI transaction xoá. Gọi thẳng worker với một hàng đã được khôi phục — đúng trạng thái worker
     * thấy khi một lượt P6 restore commit giữa lúc quét và lúc xoá. Không kiểm lại thì hàng người dùng vừa chọn giữ
     * lại bị xoá cứng, kèm bình luận của nó.
     */
    @Test
    void aVersionRestoredAfterTheScanIsNotDeleted() {
        Fixture f = newPurgeableVersion();
        ReviewVersion restored = versionRepository.findById(f.versionId()).orElseThrow();
        restored.setDeletedAt(null);
        versionRepository.saveAndFlush(restored);
        em.clear();

        assertNull(worker.deleteOne(f.versionId(), NOW.minusDays(TRASH_RETENTION_DAYS)));

        assertTrue(versionRepository.findById(f.versionId()).isPresent(), "hàng vừa khôi phục phải còn");
        assertTrue(commentRepository.findById(f.commentId()).isPresent(), "bình luận của nó cũng vậy");
        assertTrue(fakeMuxService.hasAsset(f.muxAssetId()), "media không bị dọn");
    }

    /** Head-guard của lượt quét cũng phải được kiểm lại: không thì {@code ON DELETE SET NULL} âm thầm xoá head. */
    @Test
    void aVersionThatBecameHeadAfterTheScanIsNotDeleted() {
        Fixture f = newPurgeableVersion();
        assetRepository.setCurrentVersion(f.assetId(), f.versionId());
        em.clear();

        assertNull(worker.deleteOne(f.versionId(), NOW.minusDays(TRASH_RETENTION_DAYS)));

        assertEquals(f.versionId(), assetRepository.findById(f.assetId()).orElseThrow().getCurrentVersionId(),
                "con trỏ head phải nguyên vẹn");
    }

    // ================================================================ hạ tầng test

    // ---- BG4: cửa sổ theo gói (Plan.retentionDays 30 / 90 / 365), vào câu truy vấn chứ không vào vòng lặp ------------

    @Test
    void aScaleWorkspaceKeepsTrashInsideItsPlanWindowAndPurgesBeyondIt() {
        Fixture insideWindow = newPurgeableVersion(NOW.minusDays(TRASH_RETENTION_DAYS + 1));
        Fixture beyondWindow = newPurgeableVersion(NOW.minusDays(366));
        subscribe(insideWindow, PlanCode.SCALE);
        subscribe(beyondWindow, PlanCode.SCALE);

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertTrue(versionRepository.existsById(insideWindow.versionId()), "31 ngày < 365: Scale còn giữ");
        assertFalse(versionRepository.existsById(beyondWindow.versionId()), "366 ngày > 365: xoá");
        assertEquals(1, report.candidatesByWindowDays().get(365), "một ứng viên ở cửa sổ 365");
        assertEquals(0, report.candidatesByWindowDays().get(TRASH_RETENTION_DAYS), "cửa sổ mặc định không có gì");
    }

    @Test
    void aStudioWorkspaceIsStillPurgedAfterThirtyDays() {
        Fixture f = newPurgeableVersion(NOW.minusDays(TRASH_RETENTION_DAYS + 1));
        subscribe(f, PlanCode.STUDIO);

        purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertFalse(versionRepository.existsById(f.versionId()), "Studio 30 ngày = cửa sổ mặc định hôm nay");
    }

    @Test
    void workspacesOnDifferentWindowsArePurgedCorrectlyInOneSweep() {
        // BG-4: nếu cửa sổ chỉ được lọc trong Java sau một câu "cũ nhất trước", hàng Scale còn hạn chiếm chỗ và hàng
        // không gói phía sau không tới lượt. Hai hàng cùng tuổi, hai cửa sổ, một lượt: mỗi hàng đúng số phận của nó.
        Fixture scale = newPurgeableVersion(NOW.minusDays(TRASH_RETENTION_DAYS + 1));
        subscribe(scale, PlanCode.SCALE);
        Fixture unplanned = newPurgeableVersion(NOW.minusDays(TRASH_RETENTION_DAYS + 1));

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.EXECUTE);

        assertTrue(versionRepository.existsById(scale.versionId()));
        assertFalse(versionRepository.existsById(unplanned.versionId()));
        assertEquals(1, report.deleted());
    }

    @Test
    void theDryRunReportsCandidatesPerWindow() {
        Fixture scale = newPurgeableVersion(NOW.minusDays(366));
        subscribe(scale, PlanCode.SCALE);
        Fixture unplanned = newPurgeableVersion(NOW.minusDays(TRASH_RETENTION_DAYS + 1));

        PurgeReport report = purgeService.purgeExpiredTrash(PurgeMode.DRY_RUN);

        assertEquals(2, report.candidates());
        assertEquals(1, report.candidatesByWindowDays().get(365));
        assertEquals(1, report.candidatesByWindowDays().get(TRASH_RETENTION_DAYS));
        assertTrue(versionRepository.existsById(scale.versionId()));
        assertTrue(versionRepository.existsById(unplanned.versionId()));
    }

    private Fixture newPurgeableVersion() {
        return newPurgeableVersion(LONG_AGO);
    }

    /**
     * Dựng một cây review đầy đủ: folder → asset → version, cộng một bình luận (treo vào version) và
     * một {@code ShareLinkItem} + {@code GuestSubscription} (treo vào asset). Ba thứ phụ thuộc đó tồn
     * tại chính xác vì test cascade cần cả hai chiều — cái chết theo và cái sống sót.
     *
     * <p>Mỗi lần gọi dựng workspace riêng: purge quét TOÀN hệ thống, nên assert phải bám dòng của chính
     * mình; các assert về {@code candidates()}/{@code deleted()} chỉ đúng vì mỗi test tự dựng dữ liệu
     * quá hạn của riêng nó và các test khác không để lại dòng quá hạn nào.
     */
    private Fixture newPurgeableVersion(LocalDateTime deletedAt) {
        String suffix = UUID.randomUUID().toString();
        User owner = userRepository.save(User.builder()
                .username("purge_" + suffix).email("purge_" + suffix + "@example.com")
                .role(UserRole.USER).sessionVersion(0).build());
        Profile profile = profileRepository.save(Profile.builder().name("Profile_" + suffix).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .name("WS_" + suffix).profileId(profile.getId())
                .status(WorkspaceStatus.ACTIVE).marketplaceOpen(false).build());

        ReviewFolder folder = folderRepository.saveAndFlush(ReviewFolder.builder()
                .workspaceId(workspace.getId()).name("F_" + suffix)
                .path("/F_" + suffix).depth(0).createdById(owner.getId()).build());
        ReviewAsset asset = assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(folder.getId()).workspaceId(workspace.getId())
                .name("A_" + suffix).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(owner.getId()).build());

        String muxAssetId = fakeMuxService.createAssetFromUrl("https://example.invalid/" + suffix, suffix);
        String muxPlaybackId = "pb-" + suffix;
        String r2Key = "orig/" + suffix + ".mp4";
        String thumbnailKey = "thumb/" + suffix + ".jpg";
        fakeR2Storage.putForTest(r2Key, "video-bytes", "video/mp4");
        fakeR2Storage.putForTest(thumbnailKey, "thumb-bytes", "image/jpeg");

        ReviewVersion version = versionRepository.saveAndFlush(ReviewVersion.builder()
                .assetId(asset.getId()).versionNumber(1).workspaceId(workspace.getId())
                .fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW).uploaderId(owner.getId())
                .muxAssetId(muxAssetId).muxPlaybackId(muxPlaybackId).r2Key(r2Key).thumbnailKey(thumbnailKey)
                .deletedAt(deletedAt).build());

        ShareLink shareLink = shareLinkRepository.saveAndFlush(ShareLink.builder()
                .slug("slug-" + suffix).workspaceId(workspace.getId()).createdById(owner.getId()).build());

        // Bình luận của KHÁCH — đúng thứ D9.2 chấp nhận đánh mất, nên phải là bình luận khách THẬT chứ
        // không phải một bình luận nội bộ đặt tên là "khách". CHECK `comment_author_xor` (V1:1295) bắt
        // đúng MỘT trong hai cột tác giả khác null, nên một GuestSession thật là bắt buộc — và đó cũng
        // chính là điều V9 đã ghi: GuestSession là BẢN GHI TÁC GIẢ của bình luận khách, không phải rác.
        GuestSession guestSession = guestSessionRepository.saveAndFlush(GuestSession.builder()
                .shareLinkId(shareLink.getId()).tokenHash(UUID.randomUUID().toString())
                .name("Khách " + suffix).email("guest_" + suffix + "@example.com")
                .firstSeenAt(NOW.minusDays(90)).lastSeenAt(NOW.minusDays(90))
                .expiresAt(NOW.minusDays(60)).build());
        ReviewComment comment = commentRepository.saveAndFlush(ReviewComment.builder()
                .versionId(version.getId()).body("khách nói gì đó")
                .internal(false).guestSessionId(guestSession.getId()).build());
        ShareLinkItem item = shareLinkItemRepository.saveAndFlush(ShareLinkItem.builder()
                .shareLinkId(shareLink.getId()).assetId(asset.getId())
                .createdAt(NOW.minusDays(60)).build());
        GuestSubscription subscription = guestSubscriptionRepository.saveAndFlush(GuestSubscription.builder()
                .email("guest_" + suffix + "@example.com").assetId(asset.getId())
                .shareLinkId(shareLink.getId()).unsubscribeToken(UUID.randomUUID().toString()).build());

        em.clear();
        return new Fixture(workspace.getId(), owner.getId(), folder.getId(), asset.getId(), version.getId(),
                comment.getId(), item.getId(), subscription.getId(), muxAssetId, muxPlaybackId, r2Key, thumbnailKey);
    }

    private record Fixture(String workspaceId, String ownerId, String folderId, String assetId, String versionId,
                           String commentId, String shareLinkItemId, String guestSubscriptionId,
                           String muxAssetId, String muxPlaybackId, String r2Key, String thumbnailKey) {
    }

    /**
     * Bản copy đúng khuôn RV H6: asset riêng cùng thư mục, version chung {@code r2Key}/{@code thumbnailKey}/
     * {@code muxPlaybackId} với nguồn, {@code muxAssetId} null (cột UNIQUE). Không là head của asset nào.
     */
    private String newSharedCopy(Fixture source, LocalDateTime deletedAt) {
        ReviewAsset copyAsset = assetRepository.saveAndFlush(ReviewAsset.builder()
                .folderId(source.folderId()).workspaceId(source.workspaceId())
                .name("Copy_" + UUID.randomUUID()).mediaKind(ReviewMediaKind.VIDEO)
                .createdById(source.ownerId()).build());
        ReviewVersion copy = versionRepository.saveAndFlush(ReviewVersion.builder()
                .assetId(copyAsset.getId()).versionNumber(1).workspaceId(source.workspaceId())
                .fileName("v1.mp4").mediaKind(ReviewMediaKind.VIDEO).mimeType("video/mp4")
                .sizeBytes(1024L).pipelineStatus(ReviewPipelineStatus.READY)
                .reviewState(ReviewState.AWAITING_REVIEW).uploaderId(source.ownerId())
                .r2Key(source.r2Key()).thumbnailKey(source.thumbnailKey()).muxPlaybackId(source.muxPlaybackId())
                .deletedAt(deletedAt).build());
        em.clear();
        return copy.getId();
    }

    /** Gắn gói ACTIVE (kỳ còn hạn tại {@code NOW}) cho profile sở hữu workspace của fixture. */
    private void subscribe(Fixture f, PlanCode plan) {
        String profileId = workspaceRepository.findById(f.workspaceId()).orElseThrow().getProfileId();
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(profileId).planCode(plan).status(SubscriptionStatus.ACTIVE)
                .billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(NOW.minusDays(10)).currentPeriodEnd(NOW.plusDays(20)).build());
        subscriptionMemberRepository.save(PlanSubscriptionMember.builder()
                .subscriptionId(s.getId()).profileId(profileId).addedAt(NOW).build());
    }

    private void freezeAt(LocalDateTime utcMoment) {
        Instant instant = utcMoment.toInstant(ZoneOffset.UTC);
        org.mockito.Mockito.doReturn(instant).when(clock).instant();
        org.mockito.Mockito.doReturn(ZoneId.of("UTC")).when(clock).getZone();
        org.mockito.Mockito.doAnswer(inv -> Clock.fixed(instant, inv.getArgument(0)))
                .when(clock).withZone(any());
        assertNotNull(instant);
    }
}
