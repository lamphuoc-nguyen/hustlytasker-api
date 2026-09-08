package xyz.hustlytasker.portal;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.entity.ClientShareLink;
import xyz.hustlytasker.portal.repository.ClientShareLinkRepository;
import xyz.hustlytasker.portal.service.ClientShareLinkAuthService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.portal.util.PortalTokenHasher;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F09 Giai đoạn B5 — cổng của client portal. Chưa có controller (B6/B7), nên gọi thẳng service, đúng
 * khuôn F08 B5 đã dùng cho {@code resolveGuestForWrite}.
 *
 * <p><b>Client fixture phải đi qua {@link JdbcTemplate}, không qua repository</b> — đây là cái bẫy F05 đã
 * trả giá với {@code MonthlyRank}: bảng {@code Client} có {@code updatedAt} là {@code NOT NULL} <b>không
 * có DEFAULT</b>, mà entity (bản stopgap A5 của F04) không map cột đó; {@code save()} sẽ bị Postgres từ
 * chối. {@code id} thì ngược lại — có {@code DEFAULT nextval}, nhưng entity không khai
 * {@code @GeneratedValue} nên cũng không nhờ được JPA sinh. Chèn thẳng SQL giải quyết cả hai mà không phải
 * sửa entity chỉ để phục vụ test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class PortalGateIntegrationTest {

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

    @Autowired private ClientShareLinkAuthService authService;
    @Autowired private ClientShareLinkRepository shareLinkRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private JdbcTemplate jdbc;

    private ch.qos.logback.classic.Logger auditLogger;
    private ListAppender<ILoggingEvent> auditAppender;

    @BeforeEach
    void setUpAuditCapture() {
        auditLogger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("AUTH_AUDIT");
        auditAppender = new ListAppender<>();
        auditAppender.start();
        auditLogger.addAppender(auditAppender);
    }

    @AfterEach
    void tearDownAuditCapture() {
        auditLogger.detachAppender(auditAppender);
    }

    private String auditLines() {
        return auditAppender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
    }

    // ---- fixtures ------------------------------------------------------------------------------

    // Đếm tăng dần, KHÔNG random: limiter của cổng key theo IP và cả file dùng chung một Redis
    // (F08-13). Bản cũ random trong 250 giá trị (`203.0.113.1-250`) — nhưng
    // `exceedingThePerTokenRateLimitReturnsTheSameUniformErrorRatherThanADistinctCode` tự nhận nó
    // gọi tới 2010 lần "mỗi lần một IP khác nhau", nên theo nguyên lý chuồng bồ câu CHẮC CHẮN có IP
    // bị rút lại nhiều lần trong đúng một test đó và chạm trần 60/phút/IP — làm nhiễm Redis dùng
    // chung, khiến một test KHÁC vô tình random trúng đúng IP đã bị khoá và ăn "Link không khả dụng"
    // dù không liên quan gì đến rate limit (lỗi CI 2026-09-08:
    // `aBrandBelongingToAnotherProfileNeverEntersTheScope`). Đếm tăng dần loại bỏ khả năng trùng.
    private static final java.util.concurrent.atomic.AtomicInteger IP_COUNTER = new java.util.concurrent.atomic.AtomicInteger();

    private static String isolatedIp() {
        int n = IP_COUNTER.getAndIncrement();
        return "10." + ((n >> 16) & 0xFF) + "." + ((n >> 8) & 0xFF) + "." + (n & 0xFF);
    }

    private Profile newProfile() {
        return profileRepository.save(Profile.builder().name("P_" + UUID.randomUUID()).build());
    }

    private Workspace newWorkspace(String profileId, WorkspaceStatus status) {
        return workspaceRepository.save(Workspace.builder()
                .name("WS_" + UUID.randomUUID()).profileId(profileId)
                .status(status).marketplaceOpen(true).build());
    }

    private Integer newClient(String profileId, String status, Integer parentId, boolean softDeleted) {
        return jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"parentId\", \"deletedAt\", \"updatedAt\") "
                        + "VALUES (?, ?, ?, ?, ?, now()) RETURNING id",
                Integer.class,
                "C_" + UUID.randomUUID(), profileId, status, parentId,
                softDeleted ? java.sql.Timestamp.valueOf(LocalDateTime.now().minusDays(1)) : null);
    }

    /** Trả về token THÔ; chỉ sha256 của nó được lưu. */
    private String newLink(Integer clientId, String profileId, java.util.function.Consumer<ClientShareLink.ClientShareLinkBuilder> tweak) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        ClientShareLink.ClientShareLinkBuilder b = ClientShareLink.builder()
                .tokenHash(PortalTokenHasher.hash(raw))
                .clientId(clientId)
                .profileId(profileId)
                .createdAt(LocalDateTime.now());
        if (tweak != null) tweak.accept(b);
        shareLinkRepository.save(b.build());
        return raw;
    }

    private String newLink(Integer clientId, String profileId) {
        return newLink(clientId, profileId, null);
    }

    private AppException expectUnavailable(String token) {
        return assertThrows(AppException.class, () -> authService.resolveShareToken(token, false, isolatedIp(), null));
    }

    // ---- msg#6-7: phạm vi ----------------------------------------------------------------------

    @Test
    void aValidTokenResolvesToTheClientItsOwnBrandsAndTheProfilesActiveWorkspaces() {
        Profile profile = newProfile();
        Integer root = newClient(profile.getId(), "ACTIVE", null, false);
        Integer brand = newClient(profile.getId(), "ACTIVE", root, false);
        Workspace live = newWorkspace(profile.getId(), WorkspaceStatus.ACTIVE);
        Workspace trashed = newWorkspace(profile.getId(), WorkspaceStatus.SOFT_DELETED);

        String token = newLink(root, profile.getId());
        ShareLinkScope scope = authService.resolveShareToken(token, false, isolatedIp(), null);

        assertEquals(root, scope.rootClientId());
        // msg#39 "Invalid brand" chỉ có nghĩa khi phạm vi chứa nhiều hơn một client.
        assertTrue(scope.coversClient(root), "client gốc phải nằm trong phạm vi");
        assertTrue(scope.coversClient(brand), "brand con phải nằm trong phạm vi");
        assertEquals(2, scope.clientIds().size());

        assertTrue(scope.coversWorkspace(live.getId()));
        assertFalse(scope.coversWorkspace(trashed.getId()),
                "workspace trong thùng rác không được hiện ra cho khách chọn");
    }

    @Test
    void aBrandBelongingToAnotherProfileNeverEntersTheScope() {
        Profile mine = newProfile();
        Profile other = newProfile();
        Integer root = newClient(mine.getId(), "ACTIVE", null, false);
        // parentId trỏ đúng root, nhưng hàng này thuộc profile khác — hàng rào profileId phải chặn.
        Integer foreignBrand = newClient(other.getId(), "ACTIVE", root, false);

        ShareLinkScope scope = authService.resolveShareToken(newLink(root, mine.getId()), false, isolatedIp(), null);

        assertTrue(scope.coversClient(root));
        assertFalse(scope.coversClient(foreignBrand),
                "một parentId lạc không được kéo client của profile khác vào phạm vi");
    }

    @Test
    void aSoftDeletedBrandDropsOutOfScopeWhileTheLinkItselfKeepsWorking() {
        Profile profile = newProfile();
        Integer root = newClient(profile.getId(), "ACTIVE", null, false);
        Integer deadBrand = newClient(profile.getId(), "ACTIVE", root, true);

        ShareLinkScope scope = authService.resolveShareToken(newLink(root, profile.getId()), false, isolatedIp(), null);

        assertTrue(scope.coversClient(root));
        assertFalse(scope.coversClient(deadBrand), "A11 áp cho TỪNG brand, không chỉ client gốc");
    }

    // ---- msg#4-5: mọi lỗi ra CÙNG một mã --------------------------------------------------------

    @Test
    void everyWayATokenCanFailReturnsTheExactSameError() {
        Profile profile = newProfile();
        Integer client = newClient(profile.getId(), "ACTIVE", null, false);

        String revoked = newLink(client, profile.getId(), b -> b.revokedAt(LocalDateTime.now().minusMinutes(1)));
        String expired = newLink(client, profile.getId(), b -> b.expiresAt(LocalDateTime.now().minusMinutes(1)));

        // token bịa, token sai định dạng (ngắn hơn 10 ký tự), đã revoke, đã hết hạn
        for (String bad : new String[]{UUID.randomUUID().toString().replace("-", ""), "short", revoked, expired}) {
            assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE, expectUnavailable(bad).getErrorCode());
        }
    }

    @Test
    void aTokenLongerThanTheAllowedRangeIsRejectedBeforeTouchingTheDatabase() {
        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE, expectUnavailable("x".repeat(129)).getErrorCode());
        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE, expectUnavailable("has space in it").getErrorCode());
    }

    // ---- A11 -----------------------------------------------------------------------------------

    @Test
    void softDeletingTheClientKillsItsPortalLinkImmediately() {
        Profile profile = newProfile();
        Integer client = newClient(profile.getId(), "ACTIVE", null, false);
        String token = newLink(client, profile.getId());

        // ca đối chứng: trước khi xoá, link chạy bình thường
        assertEquals(client, authService.resolveShareToken(token, false, isolatedIp(), null).rootClientId());

        jdbc.update("UPDATE \"Client\" SET \"deletedAt\" = now() WHERE id = ?", client);

        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE, expectUnavailable(token).getErrorCode(),
                "A11: soft-delete phải giết link NGAY, và trả đúng mã như token bịa");
    }

    @Test
    void aClientThatIsNotActiveKillsItsPortalLinkToo() {
        Profile profile = newProfile();
        Integer client = newClient(profile.getId(), "ACTIVE", null, false);
        String token = newLink(client, profile.getId());
        assertEquals(client, authService.resolveShareToken(token, false, isolatedIp(), null).rootClientId());

        jdbc.update("UPDATE \"Client\" SET status = 'ARCHIVED' WHERE id = ?", client);

        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE, expectUnavailable(token).getErrorCode());
    }

    // ---- msg#2 recordAccess --------------------------------------------------------------------

    @Test
    void onlyTheCallThatAsksToRecordAccessBumpsTheCounter() {
        Profile profile = newProfile();
        Integer client = newClient(profile.getId(), "ACTIVE", null, false);
        String token = newLink(client, profile.getId());
        String hash = PortalTokenHasher.hash(token);

        authService.resolveShareToken(token, false, isolatedIp(), null);
        ClientShareLink afterRead = shareLinkRepository.findByTokenHash(hash).orElseThrow();
        assertEquals(0, afterRead.getAccessCount(), "đường đọc thuần không được đếm");
        org.junit.jupiter.api.Assertions.assertNull(afterRead.getLastAccessedAt());

        authService.resolveShareToken(token, true, isolatedIp(), null);
        ClientShareLink afterRecord = shareLinkRepository.findByTokenHash(hash).orElseThrow();
        assertEquals(1, afterRecord.getAccessCount());
        org.junit.jupiter.api.Assertions.assertNotNull(afterRecord.getLastAccessedAt());
    }

    /**
     * msg#12 "audit share_link.accessed" — phát hiện thiếu lúc dựng bảng rule×path Giai đoạn F
     * (2026-08-27): B5/B7 đã ghi log kiểm tra mọi nhánh KHÁC nhưng bỏ sót đúng dòng audit mà chính
     * diagram đặt tên. Chỉ lượt {@code recordAccess=true} (mở trang chính) mới ghi, không phải mọi lần
     * resolve lại token ở các action sau (cùng phân biệt với {@code accessCount}).
     */
    @Test
    void openingThePortalWritesTheAccessAuditLineOnlyWhenRecordAccessIsTrue() {
        Profile profile = newProfile();
        Integer client = newClient(profile.getId(), "ACTIVE", null, false);
        String token = newLink(client, profile.getId());

        authService.resolveShareToken(token, false, isolatedIp(), null);
        assertFalse(auditLines().contains("event=PORTAL_SHARE_LINK_ACCESSED"),
                "resolve lại token ở một action (recordAccess=false) không phải một lượt \"mở portal\"");

        authService.resolveShareToken(token, true, isolatedIp(), null);
        String audit = auditLines();
        assertTrue(audit.contains("event=PORTAL_SHARE_LINK_ACCESSED"), audit);
        assertTrue(audit.contains("clientId=" + client), audit);
    }

    // ---- msg#3: rate limit ---------------------------------------------------------------------

    @Test
    void exceedingTheRateLimitReturnsTheSameUniformErrorRatherThan429() {
        Profile profile = newProfile();
        Integer client = newClient(profile.getId(), "ACTIVE", null, false);
        String token = newLink(client, profile.getId());
        String ip = isolatedIp();

        // 60/phút/IP — gọi tới khi bị chặn, rồi khẳng định mã trả về KHÔNG phải một mã 429 riêng.
        AppException blocked = null;
        for (int i = 0; i < 70 && blocked == null; i++) {
            try {
                authService.resolveShareToken(token, false, ip, null);
            } catch (AppException e) {
                blocked = e;
            }
        }
        org.junit.jupiter.api.Assertions.assertNotNull(blocked, "phải chạm trần trong 70 lần gọi");
        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE, blocked.getErrorCode(),
                "diagram F09 xếp rate-limited vào cùng nhánh uniform failure (msg#4-5), khác F08 B3");
        assertNotEquals(ErrorCode.SHARE_UNAVAILABLE, blocked.getErrorCode(),
                "và phải là mã của F09, không mượn mã của F08");
    }

    // ---- F15 Giai đoạn C §0 gap #2: MERGED client honors mergedIntoId ---------------------------

    @Test
    void aMergedClientsPortalLinkHonorsTheCanonicalClientItWasMergedInto() {
        Profile profile = newProfile();
        Integer canonical = newClient(profile.getId(), "ACTIVE", null, false);
        Integer merged = newClient(profile.getId(), "ACTIVE", null, false);
        // findPortalScope tự loại "mergedIntoId IS NOT NULL" — trước bản vá F15, dòng dưới đây làm
        // token của `merged` 404 ngay, đúng cái gap checklist §0 ghi lại.
        jdbc.update("UPDATE \"Client\" SET \"mergedIntoId\" = ? WHERE id = ?", canonical, merged);

        String token = newLink(merged, profile.getId());
        ShareLinkScope scope = authService.resolveShareToken(token, false, isolatedIp(), null);

        assertEquals(canonical, scope.rootClientId(),
                "link của client đã gộp phải honor theo client chính tắc (đi theo mergedIntoId)");
        assertTrue(scope.coversClient(canonical));
    }

    @Test
    void aMergeChainThatLandsOnADeadCanonicalClientStill404s() {
        Profile profile = newProfile();
        Integer deadCanonical = newClient(profile.getId(), "ACTIVE", null, true); // soft-deleted
        Integer merged = newClient(profile.getId(), "ACTIVE", null, false);
        jdbc.update("UPDATE \"Client\" SET \"mergedIntoId\" = ? WHERE id = ?", deadCanonical, merged);

        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE,
                expectUnavailable(newLink(merged, profile.getId())).getErrorCode(),
                "chuỗi mergedIntoId đi tới được một client chính tắc, nhưng client đó không còn sống");
    }

    @Test
    void aMergeCycleIsTreatedAsDeadRatherThanLoopingForever() {
        Profile profile = newProfile();
        Integer a = newClient(profile.getId(), "ACTIVE", null, false);
        Integer b = newClient(profile.getId(), "ACTIVE", null, false);
        jdbc.update("UPDATE \"Client\" SET \"mergedIntoId\" = ? WHERE id = ?", b, a);
        jdbc.update("UPDATE \"Client\" SET \"mergedIntoId\" = ? WHERE id = ?", a, b);

        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE,
                expectUnavailable(newLink(a, profile.getId())).getErrorCode(),
                "dữ liệu hỏng (vòng lặp gộp) phải kết thúc bằng 404, không phải treo/StackOverflow");
    }

    // ---- F15 Giai đoạn C §0 gap #1: msg#47 per-token rate limiter ---------------------------------

    @Test
    void exceedingThePerTokenRateLimitReturnsTheSameUniformErrorRatherThanADistinctCode() {
        Profile profile = newProfile();
        Integer client = newClient(profile.getId(), "ACTIVE", null, false);
        String token = newLink(client, profile.getId());

        // 2000/60s theo tokenHash — mỗi lần gọi dùng một IP khác nhau để KHÔNG chạm trần per-IP
        // (60/phút, msg#44) trước khi chạm trần per-token đang test ở đây.
        AppException blocked = null;
        for (int i = 0; i < 2010 && blocked == null; i++) {
            try {
                authService.resolveShareToken(token, false, isolatedIp(), null);
            } catch (AppException e) {
                blocked = e;
            }
        }
        org.junit.jupiter.api.Assertions.assertNotNull(blocked, "phải chạm trần 2000/60s trong 2010 lần gọi");
        assertEquals(ErrorCode.PORTAL_LINK_UNAVAILABLE, blocked.getErrorCode(),
                "msg#47's rate-limit thất bại phải rơi vào CÙNG uniform 404, không phải mã riêng");
    }

    // ---- token của link này không dùng được cho link khác ---------------------------------------

    @Test
    void twoLinksForDifferentClientsResolveToDifferentScopes() {
        Profile profile = newProfile();
        Integer a = newClient(profile.getId(), "ACTIVE", null, false);
        Integer b = newClient(profile.getId(), "ACTIVE", null, false);

        ShareLinkScope scopeA = authService.resolveShareToken(newLink(a, profile.getId()), false, isolatedIp(), null);
        ShareLinkScope scopeB = authService.resolveShareToken(newLink(b, profile.getId()), false, isolatedIp(), null);

        assertTrue(scopeA.coversClient(a));
        assertFalse(scopeA.coversClient(b), "token của khách A không được nhìn thấy khách B");
        assertTrue(scopeB.coversClient(b));
        assertFalse(scopeB.coversClient(a));
    }
}
